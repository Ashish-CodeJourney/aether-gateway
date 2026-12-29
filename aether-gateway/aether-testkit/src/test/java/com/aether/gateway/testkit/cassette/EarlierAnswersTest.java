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

/** While recording, a provider gets its own earlier answers back, those of the same conversation, or the recording fails. */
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eachConversationGetsItsOwnAnswerBackAlthoughBothLookTheSame(boolean streamed) {
        try (CassetteSession session = recording()) {
            ChatMessage toA = ask(session, streamed, List.of(user("I am customer A")), assistant("Your address is a@example.com"));
            ChatMessage toB = ask(session, streamed, List.of(user("I am customer B")), assistant("Your address is b@example.com"));
            assertThat(toA.content()).isEqualTo(GIVEN).isEqualTo(toB.content());

            ask(session, streamed, List.of(user("I am customer A"), toA, user("Change it")), assistant("Done"));
            ask(session, streamed, List.of(user("I am customer B"), toB, user("Change it")), assistant("Done"));
        }

        assertThat(provider.asked.get(2)).extracting(ChatMessage::content).contains("Your address is a@example.com");
        assertThat(provider.asked.get(3)).extracting(ChatMessage::content).contains("Your address is b@example.com");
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void twoAnswersToTheSameQuestionCannotBeToldApartAndFailTheRecording(boolean streamed) {
        CassetteSession session = recording();
        ChatMessage given = ask(session, streamed, List.of(user("Where do I live?")), assistant("Your address is a@example.com"));
        ask(session, streamed, List.of(user("Where do I live?")), assistant("Your address is b@example.com"));

        assertThatThrownBy(() -> ask(session, streamed, List.of(user("Where do I live?"), given, user("Change it")), assistant("Done")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("message 2").hasMessageContaining("another conversation")
                .message().doesNotContain("@example");
        assertThat(provider.asked).hasSize(2);
        assertThatThrownBy(session::close).isInstanceOf(AssertionError.class).hasMessageContaining("was not written").hasMessageContaining("message 2");
        assertThat(store.read("earlier")).isEmpty();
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
    void aHistoryThatWasShortenedIsStillTheSameConversation() {
        try (CassetteSession session = recording()) {
            ChatMessage system = new ChatMessage("system", "It is Monday");
            ChatMessage call = ask(session, false, List.of(system, user("I am A"), user("Where?")), calls("call_1", "a@example.com", "s"));
            ChatMessage answer = ask(session, false, List.of(system, user("I am A"), user("Where?"), call, result("call_1", "there")),
                    assistant("Your address is a@example.com"));
            ask(session, false, List.of(user("I am B"), user("And me?")), assistant("Your address is b@example.com"));

            ask(session, false, List.of(new ChatMessage("system", "It is Tuesday"), user("Where?"), answer, user("Change it")), assistant("Done"));
        }

        assertThat(provider.asked.getLast()).contains(assistant("Your address is a@example.com"));
    }

    @Test
    void anAnswerInAConversationItWasNotGivenInFailsTheRecordingIfItWasMasked() {
        CassetteSession session = recording();
        ChatMessage given = ask(session, false, List.of(user("I am A")), assistant("Your address is a@example.com"));

        assertThatThrownBy(() -> ask(session, false, List.of(user("I am C"), given, user("Change it")), assistant("Done")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("message 2");
        session.discard();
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
