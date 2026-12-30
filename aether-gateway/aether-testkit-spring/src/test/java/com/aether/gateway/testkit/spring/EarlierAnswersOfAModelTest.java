package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.google.genai.Client;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static org.assertj.core.api.Assertions.assertThat;

/** While recording, a Spring AI model gets its own earlier message back for the one the application was given, known by itself or by its metadata. */
@RunsFixtures
class EarlierAnswersOfAModelTest {

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return failures(Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture));
    }

    /** Knows the address of each customer. */
    static final class KnowsAddresses implements ChatModel {

        final List<Prompt> asked = new CopyOnWriteArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            asked.add(prompt);
            String first = prompt.getInstructions().getFirst().getText();
            String said = prompt.getInstructions().size() > 1 ? "Done"
                    : "Your address is " + (first.contains("somebody") ? "customer" + asked.size() : first.substring(first.length() - 1).toLowerCase()) + "@example.com";
            return new ChatResponse(List.of(new Generation(new AssistantMessage(said))));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            String said = call(prompt).getResult().getOutput().getText();
            return Flux.just(said.substring(0, 3), said.substring(3))
                    .map(piece -> new ChatResponse(List.of(new Generation(new AssistantMessage(piece)))));
        }
    }

    static final KnowsAddresses MODEL = new KnowsAddresses();

    @TestConfiguration(proxyBeanMethods = false)
    static class AddressModel {
        @Bean
        ChatModel addresses() {
            return MODEL;
        }
    }

    private static String said(ChatModel model, boolean streamed, List<Message> messages) {
        return streamed
                ? String.join("", model.stream(new Prompt(messages)).map(piece -> piece.getResult().getOutput().getText()).collectList().block(Duration.ofSeconds(10)))
                : model.call(new Prompt(messages)).getResult().getOutput().getText();
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, AddressModel.class})
    @SpringAiCassettes
    static class TalksToTwoCustomers {

        @Test
        void called(@Autowired ChatModel model) {
            talk(model, false);
        }

        @Test
        void streamed(@Autowired ChatModel model) {
            talk(model, true);
        }

        private static void talk(ChatModel model, boolean streamed) {
            List<Message> a = List.of(new UserMessage("I am customer A"));
            List<Message> b = List.of(new UserMessage("I am customer B"));
            String toA = said(model, streamed, a);
            String toB = said(model, streamed, b);
            assertThat(toA).isEqualTo("Your address is [EMAIL_1]").isEqualTo(toB);
            said(model, streamed, List.of(a.getFirst(), new AssistantMessage(toA), new UserMessage("Change it")));
        }
    }

    @Test
    void aFollowUpWhoseAnswerTwoCustomersWereGivenIsNotSent() {
        MODEL.asked.clear();

        assertThat(failuresOf("record", TalksToTwoCustomers.class)).hasSize(2).allSatisfy(EarlierAnswersOfAModelTest::saysWhatToDoAndTellsNothing);
        assertThat(MODEL.asked).hasSize(4).allSatisfy(prompt -> assertThat(prompt.getInstructions()).hasSize(1));
        assertThat(cassettes.toFile().list()).isEmpty();
    }

    private static void saysWhatToDoAndTellsNothing(Throwable refusal) {
        assertThat(Exceptions.unwrap(refusal)).isInstanceOf(AssertionError.class).hasMessageContaining("maskPersonalData = false")
                .hasMessageContaining("message object").hasMessageContaining("chat memory")
                .message().doesNotContain("example.com", "address");
    }

    /** As a database does: hands out new objects, without what it has no column for. */
    static final class Database implements ChatMemoryRepository {
        private final Map<String, List<Message>> conversations = new ConcurrentHashMap<>();
        private final boolean keepsMetadata;

        Database(boolean keepsMetadata) {
            this.keepsMetadata = keepsMetadata;
        }

        private List<Message> copies(List<Message> messages) {
            return messages.stream().<Message>map(message -> message instanceof AssistantMessage answer
                    ? AssistantMessage.builder().content(answer.getText()).toolCalls(answer.getToolCalls())
                            .properties(keepsMetadata ? Map.copyOf(answer.getMetadata()) : Map.of()).build()
                    : new UserMessage(message.getText())).toList();
        }

        @Override
        public List<String> findConversationIds() {
            return List.copyOf(conversations.keySet());
        }

        @Override
        public List<Message> findByConversationId(String id) {
            return copies(conversations.getOrDefault(id, List.of()));
        }

        @Override
        public void saveAll(String id, List<Message> messages) {
            conversations.put(id, copies(messages));
        }

        @Override
        public void deleteByConversationId(String id) {
            conversations.remove(id);
        }
    }

    /** Knows who asks only as long as the conversation says so. */
    static final class Bank implements ChatModel {
        final List<Prompt> asked = new CopyOnWriteArrayList<>();

        @Override
        public ChatResponse call(Prompt prompt) {
            asked.add(prompt);
            String said = prompt.getInstructions().stream().map(Message::getText).reduce("", String::concat);
            String answer = prompt.getInstructions().getLast().getText().startsWith("What")
                    ? "Your address is " + (said.contains("Bert") ? "bert@example.com" : "anna@example.com") : "Fine";
            return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(call(prompt));
        }
    }

    static final Bank BANK = new Bank();

    @TestConfiguration(proxyBeanMethods = false)
    static class BankModel {
        @Bean
        ChatModel bank() {
            return BANK;
        }
    }

    @SpringBootTest(classes = {OrderAssistantApplication.class, BankModel.class})
    @SpringAiCassettes
    abstract static class AnnaAndBert {
        private final boolean keepsMetadata;

        AnnaAndBert(boolean keepsMetadata) {
            this.keepsMetadata = keepsMetadata;
        }

        private void talk(ChatModel model, BiFunction<ChatClient.ChatClientRequestSpec, String, String> say) {
            ChatMemory memory = MessageWindowChatMemory.builder().chatMemoryRepository(new Database(keepsMetadata)).maxMessages(4).build();
            ChatClient client = ChatClient.builder(model).defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build()).build();
            Stream.of("anna:What is my address?", "bert:I am Bert", "bert:What is my address?", "bert:Delete it", "bert:And close my account").forEach(line -> {
                String who = line.substring(0, line.indexOf(':'));
                String what = line.substring(line.indexOf(':') + 1);
                say.apply(client.prompt().user(what).advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, who)), what);
            });
        }

        @Test
        void called(@Autowired ChatModel model) {
            talk(model, (asking, what) -> asking.call().content());
        }

        @Test
        void streamed(@Autowired ChatModel model) {
            talk(model, (asking, what) -> String.join("", asking.stream().content().collectList().block(Duration.ofSeconds(10))));
        }
    }

    @Fixture
    static class RememberedAsText extends AnnaAndBert {
        RememberedAsText() {
            super(false);
        }
    }

    @Fixture
    static class RememberedWithMetadata extends AnnaAndBert {
        RememberedWithMetadata() {
            super(true);
        }
    }

    private static List<String> askedForBert() {
        return BANK.asked.stream().filter(prompt -> prompt.getInstructions().getLast().getText().matches("Delete it|And close my account"))
                .flatMap(prompt -> prompt.getInstructions().stream()).map(Message::getText).toList();
    }

    @Test
    void withAChatMemoryOneCustomersAddressNeverGoesIntoTheConversationOfAnother() {
        BANK.asked.clear();

        assertThat(failuresOf("record", RememberedAsText.class)).hasSize(2).allSatisfy(EarlierAnswersOfAModelTest::saysWhatToDoAndTellsNothing);
        assertThat(askedForBert()).noneMatch(text -> text.contains("anna"));
        assertThat(cassettes.toFile().list()).isEmpty();
    }

    @Test
    void aChatMemoryThatKeepsTheMetadataOfAnAnswerKnowsWhichOneItIs() {
        BANK.asked.clear();

        assertThat(failuresOf("record", RememberedWithMetadata.class)).isEmpty();
        assertThat(askedForBert()).noneMatch(text -> text.contains("anna")).filteredOn(text -> text.contains("bert@example.com")).hasSize(4);
        assertThat(failuresOf("replay", RememberedWithMetadata.class)).isEmpty();
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, AddressModel.class})
    @SpringAiCassettes
    static class CannotTellTwoCustomersApart {

        @Test
        void called(@Autowired ChatModel model) {
            talk(model, false);
        }

        @Test
        void streamed(@Autowired ChatModel model) {
            talk(model, true);
        }

        private static void talk(ChatModel model, boolean streamed) {
            List<Message> question = List.of(new UserMessage("I am somebody"));
            said(model, streamed, question);
            String given = said(model, streamed, question);
            try {
                said(model, streamed, List.of(question.getFirst(), new AssistantMessage(given), new UserMessage("Change it")));
            } catch (Throwable everything) {
                // what an application's catch-all does
            }
        }
    }

    @Test
    void aFollowUpThatCouldBeAnybodysFailsTheRecordingEvenIfTheApplicationCopes() {
        assertThat(failuresOf("record", CannotTellTwoCustomersApart.class)).hasSize(2)
                .allSatisfy(EarlierAnswersOfAModelTest::saysWhatToDoAndTellsNothing);
        assertThat(cassettes.toFile().list()).isEmpty();
    }

    /** Calls the same tool twice, with another signature each time. */
    private static ProviderOnASocket gemini() {
        return new ProviderOnASocket(body -> {
            int results = body.split("\"functionResponse\"", -1).length - 1;
            String part = results == 2 ? "{\"text\":\"done\"}"
                    : "{\"functionCall\":{\"name\":\"cancelOrder\",\"args\":{\"orderId\":\"42\"}},\"thoughtSignature\":\""
                            + (results == 0 ? "RklSU1RTSUc=" : "U0VDT05EU0lH") + "\"}";
            String answer = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[" + part + "]},\"finishReason\":\"STOP\"}],"
                    + "\"usageMetadata\":{\"promptTokenCount\":1,\"candidatesTokenCount\":1,\"totalTokenCount\":2},\"modelVersion\":\"gemini-test\",\"responseId\":\"r1\"}";
            return body.contains("STREAM") ? "data: " + answer + "\n\n" : answer;
        });
    }

    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=google-genai", "spring.ai.google.genai.api-key=not-a-real-key"})
    abstract static class CancelsTwice {

        private static ChatClient.ChatClientRequestSpec asks(ChatClient.Builder client, String question) {
            return client.build().prompt(question).tools(new OrderAssistantApplication.Orders());
        }

        @Test
        void called(@Autowired ChatClient.Builder client) {
            assertThat(asks(client, "Cancel order 42, twice").call().content()).isEqualTo("done");
        }

        @Test
        void streamed(@Autowired ChatClient.Builder client) {
            assertThat(asks(client, "STREAM: cancel order 42, twice").stream().content().collectList().block(Duration.ofSeconds(20))).last().isEqualTo("done");
        }
    }

    @Fixture
    @ContextConfiguration(classes = InProduction.Address.class)
    static class InProduction extends CancelsTwice {
        static final ProviderOnASocket PROVIDER = gemini();

        @TestConfiguration(proxyBeanMethods = false)
        static class Address {
            @Bean
            Client client() {
                return RecordingRunTest.geminiClient(PROVIDER);
            }
        }
    }

    @Fixture
    @SpringAiCassettes
    @ContextConfiguration(classes = WhileRecording.Address.class)
    static class WhileRecording extends CancelsTwice {
        static final ProviderOnASocket PROVIDER = gemini();

        @TestConfiguration(proxyBeanMethods = false)
        static class Address {
            @Bean
            Client client() {
                return RecordingRunTest.geminiClient(PROVIDER);
            }
        }
    }

    private static List<String> bodies(ProviderOnASocket provider) {
        return provider.received().stream().map(ProviderOnASocket.Received::body).sorted().toList();
    }

    @Test
    void theSameToolCallTwiceIsSentBackWithTheSignatureOfEach() {
        assertThat(failuresOf("replay", InProduction.class)).isEmpty();
        assertThat(failuresOf("record", WhileRecording.class)).isEmpty();

        assertThat(bodies(InProduction.PROVIDER)).hasSize(6).filteredOn(body -> body.contains("RklSU1RTSUc") && body.contains("U0VDT05EU0lH")).hasSize(2);
        assertThat(bodies(WhileRecording.PROVIDER)).isEqualTo(bodies(InProduction.PROVIDER));
        assertThat(failuresOf("replay", WhileRecording.class)).isEmpty();
        assertThat(bodies(WhileRecording.PROVIDER)).hasSize(6);
    }
}
