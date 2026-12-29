package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.google.genai.Client;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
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
import reactor.core.publisher.Flux;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static org.assertj.core.api.Assertions.assertThat;

/** While recording, a Spring AI model gets its own earlier messages back, those of the same conversation, or the recording fails. */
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
    void aFollowUpHasTheAddressOfItsOwnCustomer() {
        MODEL.asked.clear();

        assertThat(failuresOf("record", TalksToTwoCustomers.class)).isEmpty();
        assertThat(MODEL.asked).filteredOn(prompt -> prompt.getInstructions().size() > 1).hasSize(2)
                .allSatisfy(prompt -> assertThat(prompt.getInstructions().get(1).getText()).isEqualTo("Your address is a@example.com"));
        assertThat(failuresOf("replay", TalksToTwoCustomers.class)).isEmpty();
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
                .allSatisfy(failure -> assertThat(failure).isInstanceOf(AssertionError.class).hasMessageContaining("another conversation")
                        .hasMessageContaining("message 2"));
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
