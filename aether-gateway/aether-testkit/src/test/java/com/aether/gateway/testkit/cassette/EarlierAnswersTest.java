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
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.cassette.Recorded.liveStream;
import static com.aether.gateway.testkit.cassette.Recorded.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** While recording, a provider gets its own earlier answer back for the very message the application was given. Nothing else is put back, however much it looks like one. */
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
        return recording(Redaction.defaults().excludeFields(excluded));
    }

    private CassetteSession recording(Redaction redaction) {
        return CassetteSession.builder().store(store).name("earlier").mode(CassetteMode.RECORD).answeringAsReplayed()
                .redaction(redaction)
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
    }

    /** What the application puts in its history: the message it was given, or for a stream the one it put together. */
    private ChatMessage ask(CassetteSession session, boolean streamed, List<ChatMessage> messages, ChatMessage answer) {
        provider.answers.add(answer);
        ChatCompletionRequest request = new ChatCompletionRequest("m", messages, streamed);
        if (!streamed) {
            return ((ProviderResponse.Completion) session.provider(provider).invoke(request)).response().choices().getFirst().message();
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

    /** As an application that stores its conversations has it. */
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

    private static ChatMessage thoughtful(String text, String thought, String signature) {
        return new ChatMessage("assistant", text, List.of(), null, null, List.of(ThinkingBlock.thinking(thought, signature)));
    }

    private static ChatMessage result(String id, String text) {
        return new ChatMessage("tool", text, List.of(), id);
    }

    private void refused(CassetteSession session, Runnable asking) {
        refused(session, asking, EarlierAnswersTest::saysWhatToDoAndTellsNothing);
    }

    private void refused(CassetteSession session, Runnable asking, Consumer<Throwable> says) {
        int before = provider.asked.size();
        assertThatThrownBy(asking::run).isInstanceOf(AssertionError.class).satisfies(says::accept);
        assertThat(provider.asked).hasSize(before);
        assertThatThrownBy(session::close).isInstanceOf(AssertionError.class).hasMessageContaining("was not written")
                .satisfies(says::accept);
        assertThat(store.read("earlier")).isEmpty();
        provider.answers.clear();
    }

    private static void saysWhatToDoAndTellsNothing(Throwable refusal) {
        assertThat(refusal).hasMessageContaining("maskPersonalData = false").hasMessageContaining("message object").hasMessageContaining("chat memory").message().doesNotContain("example.com", "address");
    }

    private List<ChatMessage> lastAsked() {
        return provider.asked.getLast();
    }

    /** What applications do to the history of a conversation. */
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

    @Test
    void theVeryMessageThatWasGivenGoesBackAsItWasSaidWhateverTheRestOfTheHistory() {
        try (CassetteSession session = recording()) {
            ChatMessage toA = ask(session, false, List.of(user("Where?")), assistant("Your address is a@example.com"));
            ChatMessage toB = ask(session, false, List.of(user("Where?")), assistant("Your address is b@example.com"));
            assertThat(toA).isEqualTo(toB).isEqualTo(assistant(GIVEN));

            ask(session, false, List.of(user("Shortened"), toA, user("Change it")), assistant("Done"));
            assertThat(lastAsked()).containsExactly(user("Shortened"), assistant("Your address is a@example.com"), user("Change it"));
            ask(session, false, List.of(user("Shortened"), toB, user("Change it")), assistant("Done"));
            assertThat(lastAsked()).containsExactly(user("Shortened"), assistant("Your address is b@example.com"), user("Change it"));
        }
        assertThat(store.read("earlier")).isPresent();
    }

    /** Nothing says whose it is, even when there is only one it could be. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCopyOfAMaskedAnswerIsNotPutBack(boolean streamed) {
        CassetteSession session = recording();
        ChatMessage given = ask(session, streamed, List.of(user("Where?")), assistant("Your address is a@example.com"));

        refused(session, () -> ask(session, streamed, List.of(user("Where?"), copyOf(given), user("Change it")), assistant("Done")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Your address is b@example.com\n", "Your address is **b@example.com**", "Hello B! Your address is b@example.com",
            "Your address is b@example.com. Anything else?", "<b>Your address</b> is b@example.com",
            "Your address is <a href=\"mailto:b@example.com\">b@example.com</a>", "Your address [1] is b@example.com", "Your address, B, is b@example.com",
            "Your&nbsp;address is b@example.com", "Your [address](https://shop.test/me) is b@example.com"})
    void anAnswerThatWasTidiedUpIntoAnotherCustomersIsNotPutBack(String toB) {
        CassetteSession session = recording();
        ask(session, false, List.of(user("I am A")), assistant("Your address is a@example.com"));
        ask(session, false, List.of(user("I am B")), assistant(toB));

        refused(session, () -> ask(session, false, List.of(user("I am B"), assistant(GIVEN), user("Change it")), assistant("Done")));
    }

    @Test
    void anAnswerWhoseAccentsWereComposedIsNotTakenForAnotherCustomers() {
        CassetteSession session = recording();
        ask(session, false, List.of(user("I am A")), assistant("Voil\u00e0: a@example.com"));
        ChatMessage toB = ask(session, false, List.of(user("I am B")), assistant("Voila\u0300: b@example.com"));
        ChatMessage composed = assistant(Normalizer.normalize(toB.content(), Normalizer.Form.NFC));

        refused(session, () -> ask(session, false, List.of(user("I am B"), composed, user("Change it")), assistant("Done")));
    }

    @Test
    void anAnswerFromAnotherRecordingIsNotPutBack() {
        CassetteSession first = recording();
        ChatMessage toAnna = ask(first, false, List.of(user("I am Anna")), assistant("Your address is anna@example.com"));
        first.close();
        CassetteStore untouched = CassetteStore.inMemory();
        CassetteSession second = CassetteSession.builder().store(untouched).name("second").mode(CassetteMode.RECORD).answeringAsReplayed()
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
        ask(second, false, List.of(user("I am Bert")), assistant("Your address is bert@example.com"));
        int before = provider.asked.size();

        assertThatThrownBy(() -> ask(second, false, List.of(user("I am Anna"), toAnna, user("Go on")), assistant("Done")))
                .isInstanceOf(AssertionError.class).satisfies(EarlierAnswersTest::saysWhatToDoAndTellsNothing);
        assertThat(provider.asked).hasSize(before);
        assertThatThrownBy(second::close).isInstanceOf(AssertionError.class).hasMessageContaining("was not written");
        assertThat(untouched.read("second")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatWasThoughtForOneCustomerIsNeverPutBackForAnother(boolean streamed) {
        try (CassetteSession session = recording("response.choices[*].message.thinking", "chunks[*].thinking")) {
            ask(session, streamed, List.of(user("I am A")), thoughtful("Done.", "a@example.com wants it", "signature-a"));
            ChatMessage toB = ask(session, streamed, List.of(user("I am B")), thoughtful("Done.\n", "b@example.com wants it", "signature-b"));

            ask(session, streamed, List.of(user("I am B"), assistant(toB.content().strip()), user("Go on")), assistant("Fine"));
        }

        assertThat(lastAsked()).containsExactly(user("I am B"), assistant("Done."), user("Go on"));
    }

    /** An application that cannot see it does not send it, and one whose framework never sends it must not either. */
    @Test
    void thinkingThatWasLeftOutIsNotPutBackEvenIntoTheMessageThatWasGiven() {
        try (CassetteSession session = recording("response.choices[*].message.thinking")) {
            ChatMessage given = ask(session, false, List.of(user("Where?")), thoughtful("Your address is a@example.com", "It is a", "signature-a"));
            assertThat(given.thinkingBlocks()).isEmpty();

            ask(session, false, List.of(user("Where?"), given, user("Go on")), assistant("Fine"));
        }

        assertThat(lastAsked()).containsExactly(user("Where?"), assistant("Your address is a@example.com"), user("Go on"));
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
    void thinkingIsNeverSentBackUnderASignatureThatIsNotItsOwn() {
        CassetteSession session = recording();
        ChatMessage given = ask(session, false, List.of(user("Find")), calls("call_1", "a@example.com", "signature-1"));
        ChatMessage altered = new ChatMessage("assistant", "Let me see.", given.toolCalls(), null, null, given.thinkingBlocks());

        refused(session, () -> ask(session, false, List.of(user("Find"), altered, result("call_1", "no")), assistant("Done")));
    }

    @Test
    void theSameToolCallTwiceKeepsWhatWasThoughtEachTime() {
        ChatMessage first = calls("call_1", "a@example.com", "signature-1");
        ChatMessage second = calls("call_1", "b@example.com", "signature-2");
        try (CassetteSession session = recording()) {
            ChatMessage givenFirst = ask(session, false, List.of(user("Find them")), first);
            ChatMessage givenSecond = ask(session, false, List.of(user("Find them"), givenFirst, result("call_1", "no")), second);
            ask(session, false, List.of(user("Find them"), givenFirst, result("call_1", "no"), givenSecond, result("call_1", "no")), assistant("Nobody"));
        }

        assertThat(lastAsked()).containsExactly(user("Find them"), first, result("call_1", "no"), second, result("call_1", "no"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAnswerWithNothingMaskedInItIsSentAsTheApplicationSendsIt(boolean streamed) {
        try (CassetteSession session = recording()) {
            ask(session, streamed, List.of(user("I am A")), assistant("Yes."));
            ChatMessage toB = ask(session, streamed, List.of(user("I am B")), assistant("Yes."));

            ask(session, streamed, List.of(user("I am B"), copyOf(toB), user("Go on")), assistant("Done"));
        }

        assertThat(lastAsked()).containsExactly(user("I am B"), assistant("Yes."), user("Go on"));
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

        assertThat(lastAsked()).containsExactly(user("Find"), twoCalls, result("id-1", "one"), result("id-2", "two"));
    }

    @Test
    void aCopyOfAnAnswerWhoseCallIdsWereLeftOutIsRefused() {
        CassetteSession session = recording("response.choices[*].message.toolCalls[*].id");
        ChatMessage given = ask(session, false, List.of(user("Find")),
                new ChatMessage("assistant", "", List.of(new ToolCall("id-1", "function", "find", "{}")), null));

        refused(session, () -> ask(session, false, List.of(user("Find"), copyOf(given), result(given.toolCalls().getFirst().id(), "one")), assistant("Done")),
                refusal -> assertThat(refusal).hasMessageContaining("[REDACTED]").hasMessageContaining("excludeFields").message().doesNotContain("id-1", "maskPersonalData"));
    }

    static Stream<Arguments> textsNoValueWasMaskedIn() {
        Redaction masksOnlySecrets = Redaction.defaults().withoutPii();
        return Stream.of(
                Arguments.of(Redaction.defaults(), "Hold the button [DOC_1]."),
                Arguments.of(Redaction.defaults(), "[STEP_1] open the door"),
                Arguments.of(Redaction.defaults(), "The name is [REDACTED] in the file"),
                Arguments.of(Redaction.defaults().excludeFields("request.tools"), "The name is [REDACTED] in the file"),
                Arguments.of(masksOnlySecrets, "See [DOC_1]"),
                Arguments.of(masksOnlySecrets, "Write to [EMAIL_1]"),
                Arguments.of(Redaction.defaults().pii(PiiCategory.PHONE), "Write to [EMAIL_1]"));
    }

    @ParameterizedTest
    @MethodSource("textsNoValueWasMaskedIn")
    void anExampleThatOnlyLooksLikeAPlaceholderIsSentAsItIs(Redaction redaction, String example) {
        try (CassetteSession session = recording(redaction)) {
            ask(session, false, List.of(user("How do I reset it?"), assistant(example), user("How do I open it?")), assistant("Pull"));
        }

        assertThat(lastAsked()).containsExactly(user("How do I reset it?"), assistant(example), user("How do I open it?"));
    }

    static Stream<Arguments> textsAValueMayHaveBeenMaskedIn() {
        return Stream.of(
                Arguments.of(Redaction.defaults().withoutPii(), "The key is [SECRET_1]", "maskPersonalData = false does not change that"),
                Arguments.of(Redaction.defaults().pii(PiiCategory.EMAIL), "Write to [EMAIL_1]", "Turn the masking of personal data off"),
                Arguments.of(Redaction.defaults().pattern("CUSTOMER", Pattern.compile("c-\\d+")), "You are [CUSTOMER_12]", "Redaction.pattern"),
                Arguments.of(Redaction.defaults().excludeFields("response.choices[*].message.content"), "[REDACTED]", "excludeFields"));
    }

    @ParameterizedTest
    @MethodSource("textsAValueMayHaveBeenMaskedIn")
    void anAnswerWithAPlaceholderOfThisRecordingIsRefusedWithWhatHelps(Redaction redaction, String answer, String advice) {
        CassetteSession session = recording(redaction);

        refused(session, () -> ask(session, false, List.of(user("Tell me"), assistant(answer), user("Go on")), assistant("Done")),
                refusal -> assertThat(refusal).hasMessageContaining(advice).hasMessageContaining("message object")
                        .message().containsPattern("holds \\[[A-Z]+(_\\d+)?] ").matches(text -> advice.startsWith("Turn") == text.contains("Turn the masking of personal data off")));
    }
}
