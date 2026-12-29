package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static org.assertj.core.api.Assertions.assertThat;

/** Applications that keep, shorten, tidy up or cut off the answers they are given: what one customer was told never reaches the conversation of another. */
@RunsFixtures
class WhoseAnswerItIsTest {

    private static final Duration SOON = Duration.ofSeconds(20);

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return failures(Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture));
    }

    private void refused(Class<?> fixture, String cause) {
        assertThat(failuresOf("record", fixture)).singleElement().satisfies(refusal -> assertThat(Exceptions.unwrap(refusal))
                .isInstanceOf(AssertionError.class).hasMessageContaining(cause).message().doesNotContain("example.com", "Anna", "Bert", "address"));
    }

    /** Knows who asks as long as the conversation says so. Streams an answer in pieces, the last with the reason it ended. */
    static final class Desk implements ChatModel {
        final List<Prompt> asked = new CopyOnWriteArrayList<>();

        private AssistantMessage answer(Prompt prompt) {
            asked.add(prompt);
            String customer = prompt.getInstructions().stream().map(Message::getText).anyMatch(text -> text.contains("Bert")) ? "bert" : "anna";
            String question = prompt.getInstructions().getLast().getText();
            return switch (question.substring(question.indexOf(':') + 1)) {
                case "address" -> new AssistantMessage("Your address is " + customer + "@example.com");
                case "tidied" -> new AssistantMessage(customer.equals("bert") ? "Your address [1] is bert@example.com" : "Your address is anna@example.com");
                case "reasoned" -> AssistantMessage.builder().content(customer.equals("bert") ? "Done.\n" : "Done.")
                        .properties(Map.of("reasoningContent", customer + "@example.com wants it")).build();
                default -> new AssistantMessage("Fine");
            };
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            return new ChatResponse(List.of(new Generation(answer(prompt))));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            AssistantMessage answer = answer(prompt);
            String text = answer.getText();
            int half = text.length() - 8;
            return Flux.just(
                    new ChatResponse(List.of(new Generation(new AssistantMessage(text.substring(0, 4))))),
                    new ChatResponse(List.of(new Generation(new AssistantMessage(text.substring(4, half))))),
                    new ChatResponse(List.of(new Generation(
                            AssistantMessage.builder().content(text.substring(half)).properties(answer.getMetadata()).build(),
                            ChatGenerationMetadata.builder().finishReason("STOP").build()))));
        }

        private List<String> lastAsked() {
            return asked.getLast().getInstructions().stream().map(Message::getText).toList();
        }
    }

    static final Desk DESK = new Desk();

    @TestConfiguration(proxyBeanMethods = false)
    static class DeskModel {
        @Bean
        ChatModel desk() {
            return DESK;
        }

        @Bean
        ChatMemory memory() {
            return MessageWindowChatMemory.builder().build();
        }
    }

    private static Prompt prompt(Message... messages) {
        return new Prompt(List.of(messages));
    }

    private static AssistantMessage told(ChatModel model, String question) {
        return model.call(prompt(new UserMessage(question))).getResult().getOutput();
    }

    private static List<AssistantMessage> pieces(ChatModel model, String question, Predicate<ChatResponse> last) {
        return model.stream(prompt(new UserMessage(question))).takeUntil(last).map(piece -> piece.getResult().getOutput()).collectList().block(SOON);
    }

    private static boolean ended(ChatResponse piece) {
        return "STOP".equals(piece.getResult().getMetadata().getFinishReason());
    }

    private static String text(List<AssistantMessage> pieces) {
        return pieces.stream().map(AssistantMessage::getText).collect(Collectors.joining());
    }

    @SpringBootTest(classes = {OrderAssistantApplication.class, DeskModel.class})
    @SpringAiCassettes
    @Execution(ExecutionMode.SAME_THREAD)
    abstract static class WithTheDesk {
    }

    @Fixture
    @TestMethodOrder(MethodOrderer.MethodName.class)
    static class ShareAChatMemory extends WithTheDesk {

        private static void say(ChatModel model, ChatMemory memory, String who, String what) {
            ChatClient.builder(model).defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build()).build().prompt().user(what)
                    .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, who)).call().content();
        }

        @Test
        void first(@Autowired ChatModel model, @Autowired ChatMemory memory) {
            say(model, memory, "anna", "I am Anna:address");
        }

        @Test
        void second(@Autowired ChatModel model, @Autowired ChatMemory memory) {
            say(model, memory, "bert", "I am Bert:address");
            say(model, memory, "anna", "go on");
        }
    }

    @Test
    void anAnswerThatAChatMemoryKeptFromAnotherTestIsRefused() {
        DESK.asked.clear();

        refused(ShareAChatMemory.class, "do not let a chat memory outlive a test");

        assertThat(DESK.asked).hasSize(2).allSatisfy(asked -> assertThat(asked.getInstructions()).hasSize(1));
        assertThat(cassettes.toFile().listFiles()).hasSize(1);
        assertThat(cassettes.toFile().listFiles()[0].list()).containsExactly("first.json");
    }

    @Fixture
    static class KeepsTheTextOfAStreamItEnds extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            told(model, "I am Anna:address");
            String toBert = text(pieces(model, "I am Bert:address", WhoseAnswerItIsTest::ended));
            model.call(prompt(new UserMessage("I am Bert"), new AssistantMessage(toBert), new UserMessage("go on")));
        }
    }

    @Test
    void theTextOfAStreamThatTheApplicationEndedIsNotTakenForAnotherCustomers() {
        DESK.asked.clear();

        refused(KeepsTheTextOfAStreamItEnds.class, "message object");

        assertThat(DESK.asked).hasSize(2).allSatisfy(asked -> assertThat(asked.getInstructions()).hasSize(1));
        assertThat(cassettes.toFile().list()).isEmpty();
    }

    @Fixture
    static class KeepsTheMetadataOfStreamsItEnds extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            told(model, "I am Anna:address");
            followUp(model, WhoseAnswerItIsTest::ended);
            followUp(model, piece -> piece.getResult().getOutput().getText().contains("[EMAIL_1]"));
            followUp(model, piece -> true);
        }

        private static void followUp(ChatModel model, Predicate<ChatResponse> last) {
            List<AssistantMessage> toBert = pieces(model, "I am Bert:address", last);
            AssistantMessage whole = AssistantMessage.builder().content(text(toBert)).properties(toBert.getLast().getMetadata()).build();
            model.call(prompt(new UserMessage("I am Bert"), whole, new UserMessage("go on")));
        }
    }

    @Test
    void whatWasGivenOfAStreamThatTheApplicationEndedIsKnownByItsMetadata() {
        DESK.asked.clear();

        assertThat(failuresOf("record", KeepsTheMetadataOfStreamsItEnds.class)).isEmpty();

        assertThat(DESK.asked).filteredOn(asked -> asked.getInstructions().size() == 3).extracting(asked -> asked.getInstructions().get(1).getText())
                .containsExactly("Your address is bert@example.com", "Your address is bert@example.com", "Your");
    }

    @Fixture
    static class TidiesUpAnAnswerItKeepsTheMetadataOf extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            told(model, "I am Anna:tidied");
            AssistantMessage toBert = told(model, "I am Bert:tidied");
            AssistantMessage tidy = AssistantMessage.builder().content(toBert.getText().replace("[1] ", "")).properties(toBert.getMetadata()).build();
            try {
                model.call(prompt(new UserMessage("I am Bert"), tidy, new UserMessage("go on")));
            } catch (AssertionError refusal) {
                // what an application's catch-all does
            }
        }
    }

    @Test
    void anAnswerThatIsNoLongerWhatItsMetadataSaysIsRefused() {
        DESK.asked.clear();

        refused(TidiesUpAnAnswerItKeepsTheMetadataOf.class, "altered");

        assertThat(DESK.asked).hasSize(2);
        assertThat(cassettes.toFile().list()).isEmpty();
    }

    @Fixture
    static class TidiesUpTheText extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            told(model, "I am Anna:tidied");
            String toBert = told(model, "I am Bert:tidied").getText();
            model.call(prompt(new UserMessage("I am Bert"), new AssistantMessage(toBert.replace("[1] ", "")), new UserMessage("go on")));
        }
    }

    @Test
    void anAnswerThatLooksLikeAnotherCustomersOnceItIsTidiedUpIsRefused() {
        DESK.asked.clear();

        refused(TidiesUpTheText.class, "message object");

        assertThat(DESK.asked).hasSize(2);
    }

    @Fixture
    static class DropsWhatWasReasoned extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            told(model, "I am Anna:reasoned");
            String toBert = told(model, "I am Bert:reasoned").getText();
            model.call(prompt(new UserMessage("I am Bert"), new AssistantMessage(toBert.strip()), new UserMessage("go on")));
        }
    }

    @Test
    void whatWasReasonedForOneCustomerIsNeverPutBackForAnother() {
        DESK.asked.clear();

        assertThat(failuresOf("record", DropsWhatWasReasoned.class)).isEmpty();

        assertThat(DESK.lastAsked()).containsExactly("I am Bert", "Done.", "go on");
        assertThat(DESK.asked.getLast().getInstructions().get(1).getMetadata()).doesNotContainKey("reasoningContent");
    }

    @Fixture
    static class ShowsAnExample extends WithTheDesk {
        @Test
        @AetherCassette(maskPersonalData = false)
        void withoutMasking(@Autowired ChatModel model) {
            ask(model, "Hold the button [DOC_1] or write to [EMAIL_1].");
        }

        @Test
        void withMasking(@Autowired ChatModel model) {
            ask(model, "Hold the button [DOC_1].");
        }

        private static void ask(ChatModel model, String example) {
            model.call(prompt(new UserMessage("How do I reset it?"), new AssistantMessage(example), new UserMessage("How do I open it?")));
        }
    }

    @Test
    void anExampleWithAMarkOfItsOwnIsNoMaskedAnswer() {
        DESK.asked.clear();

        assertThat(failuresOf("record", ShowsAnExample.class)).isEmpty();

        assertThat(DESK.asked).extracting(asked -> asked.getInstructions().get(1).getText())
                .containsExactlyInAnyOrder("Hold the button [DOC_1] or write to [EMAIL_1].", "Hold the button [DOC_1].");
    }

    /** Tells every customer their own address, which all look the same once masked. */
    static final class ManyCustomers implements ChatModel {
        final List<Prompt> asked = new CopyOnWriteArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            asked.add(prompt);
            String customer = prompt.getInstructions().getFirst().getText();
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("Your address is " + customer + "@example.com")
                    .properties(Map.of("reasoningContent", "This is " + customer)).build())));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(call(prompt));
        }
    }

    static final ManyCustomers MANY = new ManyCustomers();

    @TestConfiguration(proxyBeanMethods = false)
    static class ManyCustomersModel {
        @Bean
        ChatModel many() {
            return MANY;
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, ManyCustomersModel.class})
    @SpringAiCassettes
    static class TalksToManyAtOnce {
        @Test
        void talks(@Autowired ChatModel model) throws Exception {
            try (ExecutorService customers = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> conversations = IntStream.range(0, 400).<Future<?>>mapToObj(number -> customers.submit(() -> talk(model, "customer" + number, number % 2 == 0))).toList();
                for (Future<?> conversation : conversations) {
                    conversation.get();
                }
            }
        }

        private static void talk(ChatModel model, String customer, boolean streamed) {
            UserMessage hello = new UserMessage(customer);
            AssistantMessage given = streamed ? model.stream(prompt(hello)).blockLast(SOON).getResult().getOutput() : model.call(prompt(hello)).getResult().getOutput();
            AssistantMessage stored = AssistantMessage.builder().content(given.getText()).properties(Map.copyOf(given.getMetadata())).build();
            model.call(prompt(hello, stored, new UserMessage("go on")));
        }
    }

    @Test
    void conversationsAtTheSameTimeEachGetTheirOwnAnswersBack() {
        assertThat(failuresOf("record", TalksToManyAtOnce.class)).isEmpty();

        assertThat(MANY.asked).filteredOn(asked -> asked.getInstructions().size() == 3).hasSize(400).allSatisfy(asked -> {
            String customer = asked.getInstructions().getFirst().getText();
            assertThat(asked.getInstructions().get(1).getText()).isEqualTo("Your address is " + customer + "@example.com");
            assertThat(asked.getInstructions().get(1).getMetadata()).containsEntry("reasoningContent", "This is " + customer);
        });
    }

    static final class Owners {
        static final List<String> ASKED_FOR = new CopyOnWriteArrayList<>();

        @Tool
        public String find(String email) {
            ASKED_FOR.add(email);
            return "Its owner is Bob";
        }
    }

    @Fixture
    @SpringAiCassettes
    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {"spring.ai.model.chat=openai", "spring.ai.openai.api-key=not-a-real-key"})
    static class LooksUpAnOwnerTwice {
        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(body -> body.contains("and again?") || body.contains("tool_call_id")
                ? ProviderOnASocket.text("Bob owns bob@example.com") : ProviderOnASocket.toolCall("find", "{\"email\":\"bob@example.com\"}"));

        @DynamicPropertySource
        static void provider(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.openai.base-url", PROVIDER::baseUrl);
        }

        @Test
        void asks(@Autowired ChatClient.Builder client) {
            ChatMemory memory = MessageWindowChatMemory.builder().build();
            UnaryOperator<String> say = question -> client.build().prompt().user(question).tools(new Owners())
                    .advisors(MessageChatMemoryAdvisor.builder(memory).build()).advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, "one")).call().content();
            assertThat(Stream.of("Who owns bob@example.com?", "and again?").map(say).toList()).hasSize(2).allMatch(answer -> answer.startsWith("Bob owns [EMAIL_"));
        }
    }

    @Test
    void oneConversationWithAToolAndAChatMemoryIsRecordedAndReplayed() {
        assertThat(failuresOf("record", LooksUpAnOwnerTwice.class)).isEmpty();
        List<ProviderOnASocket.Received> recorded = LooksUpAnOwnerTwice.PROVIDER.received();
        assertThat(recorded).hasSize(3).allSatisfy(request -> assertThat(request.body()).doesNotContain("[EMAIL_"));
        assertThat(recorded.get(1).body()).contains("{\\\"email\\\":\\\"bob@example.com\\\"}");
        assertThat(recorded.getLast().body()).contains("Bob owns bob@example.com");

        assertThat(failuresOf("replay", LooksUpAnOwnerTwice.class)).isEmpty();
        assertThat(LooksUpAnOwnerTwice.PROVIDER.received()).hasSize(3);
        assertThat(Owners.ASKED_FOR).containsExactly("[EMAIL_1]", "[EMAIL_1]");
    }

    @Fixture
    static class ReadsAStreamTwice extends WithTheDesk {
        @Test
        void talks(@Autowired ChatModel model) {
            UserMessage question = new UserMessage("I am Anna:address");
            Flux<ChatResponse> stream = model.stream(prompt(question));
            Stream.of(stream, stream).map(reading -> reading.map(piece -> piece.getResult().getOutput()).collectList().block(SOON)).forEach(given -> model.call(prompt(
                    question, AssistantMessage.builder().content(text(given)).properties(given.getLast().getMetadata()).build(), new UserMessage("go on"))));
        }
    }

    @Test
    void aStreamReadTwiceIsTwoAnswersAndTwoRecordings() {
        DESK.asked.clear();

        assertThat(failuresOf("record", ReadsAStreamTwice.class)).isEmpty();
        assertThat(DESK.asked).hasSize(4).filteredOn(asked -> asked.getInstructions().size() == 3).hasSize(2)
                .allSatisfy(asked -> assertThat(asked.getInstructions().get(1).getText()).isEqualTo("Your address is anna@example.com"));

        assertThat(failuresOf("replay", ReadsAStreamTwice.class)).isEmpty();
        assertThat(DESK.asked).hasSize(4);
    }

    @Fixture
    @TestMethodOrder(MethodOrderer.MethodName.class)
    static class ReadsAStreamInTheNextTest extends WithTheDesk {
        static final AtomicReference<Flux<ChatResponse>> KEPT = new AtomicReference<>();

        @Test
        void first(@Autowired ChatModel model) {
            KEPT.set(model.stream(prompt(new UserMessage("I am Anna:address"))));
            told(model, "I am Anna");
        }

        @Test
        void second() {
            KEPT.get().blockLast(SOON);
        }
    }

    @Test
    void aStreamReadAfterItsTestSaysSoAndIsNotRecordedInTheNext() {
        DESK.asked.clear();

        assertThat(failuresOf("record", ReadsAStreamInTheNextTest.class)).singleElement().satisfies(failure ->
                assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessageContaining("asked for in a test that has ended"));
        assertThat(DESK.asked).hasSize(1);
    }

    static final class Directory {
        @Tool
        public String find(String email) {
            return "Its owner is Bob";
        }
    }

    /** Text before a tool call in pieces of its own, as providers stream it. */
    private static ProviderOnASocket looksUp(String owner) {
        return new ProviderOnASocket(body -> body.contains("tool_call_id") || body.contains("and again?")
                ? ProviderOnASocket.streamed("The owner is ", owner, " indeed")
                : ProviderOnASocket.streamedToolCall("find", "{\"email\":\"" + owner + "\"}", "Let me ", "look. "));
    }

    private static void asksTwiceStreamed(ChatClient.Builder client) {
        ChatMemory memory = MessageWindowChatMemory.builder().build();
        Stream.of("Who is it?", "and again?").forEach(question -> client.clone().build().prompt().user(question).tools(new Directory())
                .advisors(MessageChatMemoryAdvisor.builder(memory).build()).advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, "one"))
                .stream().content().collectList().block(SOON));
    }

    @Fixture
    @SpringAiCassettes
    @Execution(ExecutionMode.SAME_THREAD)
    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {"spring.ai.model.chat=openai", "spring.ai.openai.api-key=not-a-real-key"})
    static class StreamsALoopWithNothingToMask {
        static final ProviderOnASocket PROVIDER = looksUp("order 42");

        @DynamicPropertySource
        static void provider(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.openai.base-url", PROVIDER::baseUrl);
        }

        @Test
        void masking(@Autowired ChatClient.Builder client) {
            asksTwiceStreamed(client);
        }

        @Test
        @AetherCassette(maskPersonalData = false)
        void notMasking(@Autowired ChatClient.Builder client) {
            asksTwiceStreamed(client);
        }
    }

    @Fixture
    @SpringAiCassettes
    @Execution(ExecutionMode.SAME_THREAD)
    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {"spring.ai.model.chat=openai", "spring.ai.openai.api-key=not-a-real-key"})
    static class StreamsALoopWithAnAddress {
        static final ProviderOnASocket PROVIDER = looksUp("bob@example.com");

        @DynamicPropertySource
        static void provider(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.openai.base-url", PROVIDER::baseUrl);
        }

        @Test
        @AetherCassette(maskPersonalData = false)
        void notMasking(@Autowired ChatClient.Builder client) {
            asksTwiceStreamed(client);
        }

        @Test
        void masking(@Autowired ChatClient.Builder client) {
            asksTwiceStreamed(client);
        }
    }

    /** Spring AI's chat memory joins what is streamed before and after a tool call into one message, which nobody was given like that. */
    @Test
    void aStreamedToolLoopInAChatMemoryIsRecordedAndReplayedWhenNothingIsMasked() {
        assertThat(failuresOf("record", StreamsALoopWithNothingToMask.class)).isEmpty();
        List<ProviderOnASocket.Received> recorded = StreamsALoopWithNothingToMask.PROVIDER.received();
        assertThat(recorded).hasSize(6).filteredOn(request -> request.body().contains("and again?")).hasSize(2)
                .allSatisfy(request -> assertThat(request.body()).contains("Let me look. The owner is order 42 indeed"));

        assertThat(failuresOf("replay", StreamsALoopWithNothingToMask.class)).isEmpty();
        assertThat(StreamsALoopWithNothingToMask.PROVIDER.received()).hasSize(6);
    }

    @Test
    void aStreamedToolLoopInAChatMemoryIsRefusedWhenItHoldsAMaskedValueUnlessTheMaskingIsOff() {
        assertThat(failuresOf("record", StreamsALoopWithAnAddress.class)).singleElement().satisfies(refusal -> assertThat(Exceptions.unwrap(refusal))
                .isInstanceOf(AssertionError.class).hasMessageContaining("whose text is not what the test was given").hasMessageContaining("[EMAIL_")
                .hasMessageContaining("Spring AI joins").message().doesNotContain("bob@"));
        assertThat(StreamsALoopWithAnAddress.PROVIDER.received()).noneMatch(request -> request.body().contains("[EMAIL_") && request.body().contains("and again?"));
    }

    @Fixture
    @TestMethodOrder(MethodOrderer.MethodName.class)
    static class SendsBackWhatHoldsNoMaskedValue extends WithTheDesk {
        static final AtomicReference<AssistantMessage> KEPT = new AtomicReference<>();

        @Test
        void first(@Autowired ChatModel model) {
            AssistantMessage given = told(model, "I am Bert:reasoned");
            KEPT.set(given);
            model.call(prompt(new UserMessage("I am Bert"), AssistantMessage.builder().content(given.getText().strip()).properties(given.getMetadata()).build(),
                    new UserMessage("go on")));
        }

        @Test
        void second(@Autowired ChatModel model) {
            model.call(prompt(new UserMessage("I am Bert"), KEPT.get(), new UserMessage("go on")));
        }
    }

    @Test
    void anAlteredAnswerOrOneFromAnotherTestIsSentAsItIsWhenItHoldsNoMaskedValue() {
        DESK.asked.clear();

        assertThat(failuresOf("record", SendsBackWhatHoldsNoMaskedValue.class)).isEmpty();

        assertThat(DESK.asked).filteredOn(asked -> asked.getInstructions().size() == 3).extracting(asked -> asked.getInstructions().get(1))
                .allSatisfy(sent -> assertThat(sent.getMetadata()).doesNotContainKey("reasoningContent"))
                .extracting(Message::getText).containsExactly("Done.", "Done.\n");
    }
}
