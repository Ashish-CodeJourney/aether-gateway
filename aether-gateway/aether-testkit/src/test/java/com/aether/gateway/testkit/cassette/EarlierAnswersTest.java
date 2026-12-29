package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.cassette.Recorded.liveStream;
import static com.aether.gateway.testkit.cassette.Recorded.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** While recording, a provider gets its own earlier answer back when it can only be that one; otherwise the recording fails. */
class EarlierAnswersTest {

    private static final String GIVEN = "Your address is [EMAIL_1]";

    private final CassetteStore store = CassetteStore.inMemory();
    private final Scripted provider = new Scripted();

    /** Gives the answers it was scripted with, in order, called or streamed. */
    private static final class Scripted implements ProviderAdapter {
        private final Deque<ChatMessage> answers = new ArrayDeque<>();
        private final List<List<ChatMessage>> asked = new ArrayList<>();

        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            asked.add(request.messages());
            return new ProviderResponse.Completion(new ChatCompletionResponse("1", "chat.completion", 0, "m",
                    List.of(new ChatCompletionChoice(0, answers.pop(), "stop")), null));
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            asked.add(request.messages());
            ChatMessage answer = answers.pop();
            int half = answer.content().length() / 2;
            Stream<StreamChunk> thinking = answer.thinkingBlocks().stream().flatMap(block -> Stream.of(
                    StreamChunk.thinking("1", 0, ThinkingBlock.thinking(block.thinking(), null)),
                    StreamChunk.thinking("1", 0, ThinkingBlock.thinking(null, block.signature()))));
            Stream<StreamChunk> rest = Stream.of(
                    new StreamChunk("1", 0, answer.content().substring(0, half), false),
                    new StreamChunk("1", 0, answer.content().substring(half), true, IntStream.range(0, answer.toolCalls().size()).mapToObj(index -> {
                        ToolCall call = answer.toolCalls().get(index);
                        return new ToolCallDelta(index, call.id(), call.functionName(), call.argumentsJson());
                    }).toList(), "stop"));
            return liveStream(Stream.concat(thinking, rest).toList(), null);
        }
    }

    private CassetteSession recording(String... excluded) {
        return CassetteSession.builder().store(store).name("earlier").mode(CassetteMode.RECORD).answeringAsReplayed()
                .redaction(Redaction.defaults().excludeFields(excluded))
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
    }

    /** What the application puts in its history: a copy, as one that stores its conversations does. */
    private ChatMessage ask(CassetteSession session, boolean streamed, List<ChatMessage> messages, ChatMessage answer) {
        provider.answers.add(answer);
        ChatCompletionRequest request = new ChatCompletionRequest("m", messages, streamed);
        if (!streamed) {
            ChatMessage given = ((ProviderResponse.Completion) session.provider(provider).invoke(request)).response().choices().getFirst().message();
            return copyOf(given);
        }
        List<StreamChunk> chunks = read(session.provider(provider).invokeStreaming(request));
        assertThat(chunks).isNotEmpty();
        List<ThinkingBlock> thinking = chunks.stream().map(StreamChunk::thinkingDelta).filter(java.util.Objects::nonNull).toList();
        String text = thinking.stream().map(ThinkingBlock::thinking).filter(java.util.Objects::nonNull).collect(Collectors.joining());
        String signature = thinking.stream().map(ThinkingBlock::signature).filter(java.util.Objects::nonNull).collect(Collectors.joining());
        return new ChatMessage("assistant", chunks.stream().map(StreamChunk::deltaContent).collect(Collectors.joining()),
                chunks.stream().flatMap(chunk -> chunk.toolCallDeltas().stream())
                        .map(call -> new ToolCall(call.id(), "function", call.functionName(), call.argumentsFragment())).toList(),
                null, null, thinking.isEmpty() ? List.of() : List.of(ThinkingBlock.thinking(text, signature)));
    }

    private static ChatMessage copyOf(ChatMessage message) {
        return new ChatMessage(message.role(), message.content(), message.toolCalls(), message.toolCallId(), null, message.thinkingBlocks());
    }

    private static ChatMessage user(String text) {
        return new ChatMessage("user", text);
    }

    private static ChatMessage assistant(String text) {
        return new ChatMessage("assistant", text);
    }

    private static ChatMessage calls(String id, String email, String signature) {
        return new ChatMessage("assistant", "", List.of(new ToolCall(id, "function", "find", "{\"email\":\"" + email + "\"}")), null, null,
                List.of(ThinkingBlock.thinking("It is " + email, signature)));
    }

    private static ChatMessage result(String id, String text) {
        return new ChatMessage("tool", text, List.of(), id);
    }

    private void refused(CassetteSession session, Runnable asking) {
        int before = provider.asked.size();
        assertThatThrownBy(asking::run).isInstanceOf(AssertionError.class).satisfies(EarlierAnswersTest::saysWhatToDoAndTellsNothing);
        assertThat(provider.asked).hasSize(before);
        assertThatThrownBy(session::close).isInstanceOf(AssertionError.class).hasMessageContaining("was not written")
                .satisfies(EarlierAnswersTest::saysWhatToDoAndTellsNothing);
        assertThat(store.read("earlier")).isEmpty();
        provider.answers.clear();
    }

    private static void saysWhatToDoAndTellsNothing(Throwable refusal) {
        assertThat(refusal).hasMessageContaining("maskPersonalData = false").hasMessageContaining("one conversation per test").message().doesNotContain("example.com", "address");
    }

    /** What applications do to the history of a conversation. The last message but one is the answer, as it was given to B. */
    static Stream<List<ChatMessage>> historiesOfB() {
        ChatMessage given = assistant(GIVEN);
        ChatMessage change = user("Change it");
        return Stream.of(
                List.of(user("I am B"), assistant("Hello"), user("Where?"), given, change),
                List.of(user("Where?"), given, change),
                List.of(given, change),
                List.of(new ChatMessage("system", "It is Tuesday"), user("I am B"), assistant("Hello"), user("Where?"), given, change),
                List.of(new ChatMessage("system", "Earlier, B said hello."), user("Where?"), given, change));
    }

    @ParameterizedTest
    @MethodSource("historiesOfB")
    void anAnswerThatTwoCustomersWereGivenIsNeverPutBack(List<ChatMessage> history) {
        for (boolean streamed : List.of(false, true)) {
            CassetteSession session = recording();
            ask(session, streamed, List.of(user("Where?")), assistant("Your address is a@example.com"));
            ask(session, streamed, List.of(user("I am B"), assistant("Hello"), user("Where?")), assistant("Your address is b@example.com"));

            refused(session, () -> ask(session, streamed, history, assistant("Done")));
        }
    }

    /** B's answer was tidied up by the application, and now it is word for word what A was given. */
    @ParameterizedTest
    @ValueSource(strings = {"Your address is b@example.com\n", "Your address is b@example.com.", "Your address is **b@example.com**",
            "Hello B! Your address is b@example.com", "Your address is b@example.com. Anything else?"})
    void anAnswerThatOnlyLooksLikeAnotherCustomersAfterItWasAlteredIsNotPutBack(String toB) {
        CassetteSession session = recording();
        ask(session, false, List.of(user("Where?")), assistant("Your address is a@example.com"));
        ask(session, false, List.of(user("I am B")), assistant(toB));

        refused(session, () -> ask(session, false, List.of(user("I am B"), assistant(GIVEN), user("Change it")), assistant("Done")));
    }

    @Test
    void anAnswerWhoseThinkingOrToolCallWasDroppedIsNotTakenForAnotherCustomers() {
        CassetteSession session = recording();
        ask(session, false, List.of(user("I am A")), assistant("Your address is a@example.com"));
        ask(session, false, List.of(user("I am B")), new ChatMessage("assistant", "Your address is b@example.com",
                List.of(new ToolCall("call_1", "function", "check", "{}")), null, null, List.of(ThinkingBlock.thinking("Hm", "signature"))));

        refused(session, () -> ask(session, false, List.of(user("I am B"), assistant(GIVEN), user("Change it")), assistant("Done")));
    }

    @Test
    void aMaskedAnswerThatWasAlteredCannotBePutBack() {
        CassetteSession session = recording();
        ask(session, false, List.of(user("I am A")), assistant("Your address is a@example.com. Anything else?"));

        refused(session, () -> ask(session, false, List.of(user("I am A"), assistant(GIVEN), user("Change it")), assistant("Done")));
    }

    @Test
    void thinkingIsNeverSentBackUnderASignatureThatIsNotItsOwn() {
        CassetteSession session = recording();
        ChatMessage given = ask(session, false, List.of(user("Find")), calls("call_1", "a@example.com", "signature-1"));
        ChatMessage altered = new ChatMessage("assistant", "Let me see.", given.toolCalls(), null, null, given.thinkingBlocks());

        refused(session, () -> ask(session, false, List.of(user("Find"), altered, result("call_1", "no")), assistant("Done")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAnswerThatOnlyOneCustomerWasGivenIsPutBackWhateverBecameOfTheHistory(boolean streamed) {
        try (CassetteSession session = recording()) {
            ChatMessage toA = ask(session, streamed, List.of(user("I am A"), user("Where?")), assistant("Your address is a@example.com"));
            ChatMessage toB = ask(session, streamed, List.of(user("I am B")), assistant("Hello B, b@example.com is yours"));

            ask(session, streamed, List.of(user("Shortened"), toA, user("Change it")), assistant("Done"));
            ask(session, streamed, List.of(user("Shortened"), toB, user("Change it")), assistant("Done"));
        }

        assertThat(provider.asked.get(2)).contains(assistant("Your address is a@example.com"));
        assertThat(provider.asked.get(3)).contains(assistant("Hello B, b@example.com is yours"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theSameAnswerGivenTwiceIsPutBack(boolean streamed) {
        try (CassetteSession session = recording()) {
            ask(session, streamed, List.of(user("Where?")), assistant("Your address is a@example.com"));
            ChatMessage again = ask(session, streamed, List.of(user("Where, please?")), assistant("Your address is a@example.com"));

            ask(session, streamed, List.of(user("Shortened"), again, user("Change it")), assistant("Done"));
        }

        assertThat(provider.asked.getLast()).contains(assistant("Your address is a@example.com"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theSameToolCallTwiceKeepsWhatWasThoughtEachTime(boolean streamed) {
        ChatMessage first = calls("call_1", "a@example.com", "signature-1");
        ChatMessage second = calls("call_1", "b@example.com", "signature-2");
        try (CassetteSession session = recording()) {
            ChatMessage givenFirst = ask(session, streamed, List.of(user("Find them")), first);
            ChatMessage givenSecond = ask(session, streamed, List.of(user("Find them"), givenFirst, result("call_1", "no")), second);
            ask(session, streamed, List.of(user("Find them"), givenFirst, result("call_1", "no"), givenSecond, result("call_1", "no")), assistant("Nobody"));
        }

        assertThat(provider.asked.getLast()).containsExactly(user("Find them"), first, result("call_1", "no"), second, result("call_1", "no"));
    }

    @Test
    void theVeryMessageThatWasGivenIsKnownWhateverTheRestSays() {
        try (CassetteSession session = recording()) {
            List<ChatMessage> given = Stream.of("a", "b").map(customer -> {
                provider.answers.add(assistant("Your address is " + customer + "@example.com"));
                return ((ProviderResponse.Completion) session.provider(provider).invoke(new ChatCompletionRequest("m", List.of(user("Where?")), false)))
                        .response().choices().getFirst().message();
            }).toList();

            ask(session, false, List.of(user("Shortened"), given.getFirst(), user("Change it")), assistant("Done"));
        }

        assertThat(provider.asked.getLast()).contains(assistant("Your address is a@example.com"));
    }

    @Test
    void anAnswerWithNothingMaskedInItIsSentAsTheApplicationSendsIt() {
        try (CassetteSession session = recording()) {
            ask(session, false, List.of(user("I am A")), assistant("Hello"));
            ask(session, false, List.of(user("I am B")), assistant("Hello"));

            ask(session, false, List.of(user("Another example"), assistant("Hello"), user("Go on")), assistant("Done"));
        }

        assertThat(provider.asked.getLast()).containsExactly(user("Another example"), assistant("Hello"), user("Go on"));
    }

    @Test
    void aResultGoesToTheCallItAnswersAlthoughEveryIdWasLeftOut() {
        ChatMessage twoCalls = new ChatMessage("assistant", "", List.of(new ToolCall("id-1", "function", "find", "{}"), new ToolCall("id-2", "function", "find", "{}")), null);
        try (CassetteSession session = recording("response.choices[*].message.toolCalls[*].id")) {
            ChatMessage given = ask(session, false, List.of(user("Find")), twoCalls);
            String id = given.toolCalls().getFirst().id();
            assertThat(id).isNotEqualTo("id-1");

            ask(session, false, List.of(user("Find"), given, result(id, "one"), result(id, "two")), assistant("Done"));
        }

        assertThat(provider.asked.getLast()).containsExactly(user("Find"), twoCalls, result("id-1", "one"), result("id-2", "two"));
    }
}
