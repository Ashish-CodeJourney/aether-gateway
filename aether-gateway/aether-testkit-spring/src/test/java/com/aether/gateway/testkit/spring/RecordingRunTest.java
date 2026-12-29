package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMismatchError;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication.OrderAssistant;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;

/** A recording run asks the provider what production asks, and shows the test what its replay will show it. */
@RunsFixtures
class RecordingRunTest {

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(String mode, Class<?> fixture) {
        return Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture);
    }

    private String written(String name) throws IOException {
        return Files.readString(cassettes.resolve(name + ".json"));
    }

    static final class Crm {

        final List<String> askedFor = new CopyOnWriteArrayList<>();

        @Tool(description = "Finds who an address belongs to")
        public String owner(String email) {
            askedFor.add(email);
            return email.equals("bob@example.com") ? "Bob, whose manager is alice@example.org" : "nobody known as " + email + ", ask carol@example.net";
        }
    }

    /** Calls the tool with an address it found out itself, and then repeats what the tool said. */
    static final class ModelThatKnowsAnAddress implements ChatModel {

        final List<Prompt> asked = new CopyOnWriteArrayList<>();

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().model("crm-model").build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            asked.add(prompt);
            return prompt.getInstructions().getLast() instanceof ToolResponseMessage results
                    ? answer(new AssistantMessage("The CRM says: " + results.getResponses().getFirst().responseData()))
                    : answer(AssistantMessage.builder().content("I will look up bob@example.com.")
                            .properties(Map.of("only-this-provider", "knows"))
                            .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "owner", "{\"email\":\"bob@example.com\"}"))).build());
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(call(prompt));
        }

        private static ChatResponse answer(AssistantMessage message) {
            return new ChatResponse(List.of(new Generation(message)));
        }
    }

    static final ModelThatKnowsAnAddress CRM_MODEL = new ModelThatKnowsAnAddress();

    @TestConfiguration(proxyBeanMethods = false)
    static class CrmModel {
        @Bean
        ChatModel crmModel() {
            return CRM_MODEL;
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, CrmModel.class})
    @SpringAiCassettes
    static class LooksUpAnAddress {

        @Test
        @AetherCassette("crm/masked")
        void asks(@Autowired ChatClient.Builder client) {
            Crm crm = new Crm();

            String answer = client.build().prompt("Who is responsible for order 7?").tools(crm).call().content();

            assertThat(crm.askedFor).containsExactly("[EMAIL_1]");
            assertThat(answer).contains("nobody known as [EMAIL_1]");
        }

        @Test
        @AetherCassette("crm/streamed")
        void asksForAStream(@Autowired ChatClient.Builder client) {
            Crm crm = new Crm();

            assertThat(client.build().prompt("Who is responsible for order 7?").tools(crm).stream().content().collectList().block())
                    .last().asString().contains("nobody known as [EMAIL_1]");
            assertThat(crm.askedFor).containsExactly("[EMAIL_1]");
        }

        @Test
        @AetherCassette(value = "crm/as-it-is", maskPersonalData = false)
        void asksWithTheRealAddress(@Autowired ChatClient.Builder client) {
            Crm crm = new Crm();

            String answer = client.build().prompt("Who is responsible for order 7?").tools(crm).call().content();

            assertThat(crm.askedFor).containsExactly("bob@example.com");
            assertThat(answer).contains("alice@example.org");
        }
    }

    @Test
    void aToolLoopWhoseDataIsMaskedReplaysAsItWasRecorded() throws IOException {
        assertThat(failures(run("record", LooksUpAnAddress.class))).isEmpty();
        List<Prompt> askedLive = List.copyOf(CRM_MODEL.asked);

        assertThat(askedLive).hasSize(6);
        assertThat(askedLive.stream().filter(prompt -> prompt.getInstructions().getLast() instanceof ToolResponseMessage)).hasSize(3)
                .allSatisfy(followUp -> assertThat(saidByTheModel(followUp)).satisfies(message -> {
                    assertThat(message.getText()).isEqualTo("I will look up bob@example.com.");
                    assertThat(message.getToolCalls().getFirst().arguments()).contains("bob@example.com");
                    assertThat(message.getMetadata()).containsEntry("only-this-provider", "knows");
                }));
        assertThat(written("crm/masked")).contains("[EMAIL_1]", "[EMAIL_2]").doesNotContain("@example");
        assertThat(written("crm/as-it-is")).contains("bob@example.com", "alice@example.org");

        assertThat(failures(run("replay", LooksUpAnAddress.class))).isEmpty();
        assertThat(CRM_MODEL.asked).hasSize(6);
    }

    private static AssistantMessage saidByTheModel(Prompt prompt) {
        return prompt.getInstructions().stream().filter(AssistantMessage.class::isInstance).map(AssistantMessage.class::cast).findFirst().orElseThrow();
    }

    private static ProviderOnASocket deepSeek() {
        return new ProviderOnASocket(body -> body.contains("tool_call_id") ? ProviderOnASocket.text("done")
                : "{\"id\":\"x\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"deepseek-reasoner\",\"choices\":[{\"index\":0,"
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"\",\"reasoning_content\":\"I must think\",\"tool_calls\":[{\"id\":\"call_1\","
                        + "\"type\":\"function\",\"function\":{\"name\":\"cancelOrder\",\"arguments\":\"{\\\"orderId\\\":\\\"42\\\"}\"}}]},"
                        + "\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}");
    }

    private static ProviderOnASocket gemini() {
        return new ProviderOnASocket(body -> "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":["
                + (body.contains("functionResponse") ? "{\"text\":\"done\"}"
                        : "{\"functionCall\":{\"name\":\"cancelOrder\",\"args\":{\"orderId\":\"42\"}},\"thoughtSignature\":\"SW11c3R0aGluaw==\"}")
                + "]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":1,\"candidatesTokenCount\":1,\"totalTokenCount\":2},\"modelVersion\":\"gemini-test\",\"responseId\":\"r1\"}");
    }

    private static List<String> bodies(ProviderOnASocket provider) {
        return provider.received().stream().map(ProviderOnASocket.Received::body).toList();
    }

    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=deepseek", "spring.ai.deepseek.api-key=not-a-real-key", "spring.ai.deepseek.chat.model=deepseek-reasoner"})
    abstract static class AsksDeepSeek {
        @Test
        void asks(@Autowired OrderAssistant assistant) {
            assertThat(assistant.ask("Cancel order 42")).isEqualTo("done");
        }
    }

    @Fixture
    static class DeepSeekInProduction extends AsksDeepSeek {
        static final ProviderOnASocket PROVIDER = deepSeek();

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.deepseek.base-url", PROVIDER::baseUrl);
        }
    }

    @Fixture
    @SpringAiCassettes
    static class DeepSeekRecorded extends AsksDeepSeek {
        static final ProviderOnASocket PROVIDER = deepSeek();

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.deepseek.base-url", PROVIDER::baseUrl);
        }
    }

    static Client geminiClient(ProviderOnASocket provider) {
        return Client.builder().apiKey("not-a-real-key")
                .httpOptions(HttpOptions.builder().baseUrl(provider.baseUrl().replace("/v1", "")).build()).build();
    }

    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=google-genai", "spring.ai.google.genai.api-key=not-a-real-key"})
    abstract static class AsksGemini {
        @Test
        void asks(@Autowired OrderAssistant assistant) {
            assertThat(assistant.ask("Cancel order 42")).isEqualTo("done");
        }
    }

    @Fixture
    @ContextConfiguration(classes = GeminiInProduction.Address.class)
    static class GeminiInProduction extends AsksGemini {
        static final ProviderOnASocket PROVIDER = gemini();

        @TestConfiguration(proxyBeanMethods = false)
        static class Address {
            @Bean
            Client client() {
                return geminiClient(PROVIDER);
            }
        }
    }

    @Fixture
    @SpringAiCassettes
    @ContextConfiguration(classes = GeminiRecorded.Address.class)
    static class GeminiRecorded extends AsksGemini {
        static final ProviderOnASocket PROVIDER = gemini();

        @TestConfiguration(proxyBeanMethods = false)
        static class Address {
            @Bean
            Client client() {
                return geminiClient(PROVIDER);
            }
        }
    }

    @Test
    void aRecordingRunSendsTheReasoningOfAnEarlierAnswerBackAsProductionDoes() {
        assertThat(failures(run("replay", DeepSeekInProduction.class))).isEmpty();
        assertThat(failures(run("record", DeepSeekRecorded.class))).isEmpty();

        assertThat(bodies(DeepSeekInProduction.PROVIDER)).hasSize(2).last().asString().contains("\"reasoning_content\":\"I must think\"");
        assertThat(bodies(DeepSeekRecorded.PROVIDER)).isEqualTo(bodies(DeepSeekInProduction.PROVIDER));
        assertThat(failures(run("replay", DeepSeekRecorded.class))).isEmpty();
        assertThat(bodies(DeepSeekRecorded.PROVIDER)).hasSize(2);
    }

    @Test
    void aRecordingRunSendsAProvidersSignaturesBackAsProductionDoes() {
        assertThat(failures(run("replay", GeminiInProduction.class))).isEmpty();
        assertThat(failures(run("record", GeminiRecorded.class))).isEmpty();

        assertThat(bodies(GeminiInProduction.PROVIDER)).hasSize(2).last().asString().contains("SW11c3R0aGluaw");
        assertThat(bodies(GeminiRecorded.PROVIDER)).isEqualTo(bodies(GeminiInProduction.PROVIDER));
        assertThat(failures(run("replay", GeminiRecorded.class))).isEmpty();
        assertThat(bodies(GeminiRecorded.PROVIDER)).hasSize(2);
    }

    @Fixture
    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=ollama", "spring.ai.ollama.chat.model=qwen3", "spring.ai.ollama.chat.num-predict=-1"})
    @SpringAiCassettes
    static class AsksOllamaWithoutALimit {
        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(body -> "{\"model\":\"qwen3\",\"created_at\":\"2026-01-01T00:00:00Z\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"hi\"},\"done\":true}");

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.ollama.base-url", () -> PROVIDER.baseUrl().replace("/v1", ""));
        }

        @Test
        @AetherCassette("ollama")
        void asks(@Autowired ChatModel model) {
            assertThat(model.call("hello")).isEqualTo("hi");
        }
    }

    @Test
    void aModelWithoutATokenLimitIsRecorded() throws IOException {
        assertThat(failures(run("record", AsksOllamaWithoutALimit.class))).isEmpty();

        assertThat(AsksOllamaWithoutALimit.PROVIDER.received()).singleElement()
                .satisfies(request -> assertThat(request.body()).contains("\"num_predict\":-1"));
        assertThat(written("ollama")).contains("\"maxTokens\": -1");
        assertThat(failures(run("replay", AsksOllamaWithoutALimit.class))).isEmpty();
    }

    static final class Repeats implements ChatModel {
        @Override
        public ChatResponse call(Prompt prompt) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage("you said " + prompt.getContents()))));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RepeatingModel {
        @Bean
        ChatModel repeats() {
            return new Repeats();
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, RepeatingModel.class})
    @SpringAiCassettes
    static class AsksBeyondTheGatewaysLimits {
        @Test
        @AetherCassette("limits")
        void asks(@Autowired ChatModel model) {
            model.call(new Prompt("hi", ChatOptions.builder().model("m").maxTokens(0).topK(0).topP(1.5).frequencyPenalty(3.0).presencePenalty(-2.5).build()));
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, RepeatingModel.class})
    @SpringAiCassettes
    static class AsksWithAnotherTopK {
        @Test
        @AetherCassette("limits")
        void asks(@Autowired ChatModel model) {
            model.call(new Prompt("hi", ChatOptions.builder().model("m").maxTokens(0).topK(-1).topP(1.5).frequencyPenalty(3.0).presencePenalty(-2.5).build()));
        }
    }

    @Test
    void optionsTheGatewayWouldRefuseAreRecordedAndCompared() {
        assertThat(failures(run("record", AsksBeyondTheGatewaysLimits.class))).isEmpty();
        assertThat(failures(run("replay", AsksBeyondTheGatewaysLimits.class))).isEmpty();
        assertThat(onlyFailure(run("replay", AsksWithAnotherTopK.class))).isInstanceOf(CassetteMismatchError.class).hasMessageContaining("topK");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, RepeatingModel.class})
    @SpringAiCassettes
    static class AsksOncePerColour {

        @ParameterizedTest
        @ValueSource(strings = {"red", "blue"})
        @AetherCassette("colours")
        void asks(String colour, @Autowired ChatModel model) {
            assertThat(model.call(colour)).isEqualTo("you said " + colour);
        }
    }

    @Test
    void aNamedCassetteOfAParameterizedTestHasOneFilePerInvocation() throws IOException {
        assertThat(failures(run("record", AsksOncePerColour.class))).isEmpty();
        assertThat(failures(run("replay", AsksOncePerColour.class))).isEmpty();

        try (Stream<Path> files = Files.list(cassettes)) {
            assertThat(files.map(file -> file.getFileName().toString())).containsExactlyInAnyOrder("colours-1.json", "colours-2.json");
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, RepeatingModel.class}, properties = {
            "crm.password=pa\"ss-word-1234567", "openai.key=zebra-crossing-0123456789", "backup.api-key-2=walrus-parade-9876543210", "db.password=short77",
            "billing.apiKey=gecko-marching-1112131415", "vault.secret.primary=lemur-parade-5555555555", "app.max-tokens=1000000", "app.token-uri=an-ordinary-address", "PWD=/work/support", "crm.db-pwd=heron-landing-24680"})
    @SpringAiCassettes
    static class SendsEveryKindOfSecret {
        @Test
        @AetherCassette("names")
        void asks(@Autowired ChatModel model, @Autowired Environment settings) {
            model.call(Stream.of("openai.key", "backup.api-key-2", "db.password", "billing.apiKey", "vault.secret.primary", "app.max-tokens", "app.token-uri", "PWD", "crm.db-pwd")
                    .map(settings::getRequiredProperty).reduce("", (all, value) -> all + " " + value)
                    + " {\"p\":\"" + settings.getRequiredProperty("crm.password").replace("\"", "\\\"") + "\"}");
        }
    }

    @Test
    void aSettingIsASecretWhereverItsNameSaysSo() throws IOException {
        assertThat(failures(run("record", SendsEveryKindOfSecret.class))).isEmpty();

        assertThat(written("names")).contains("1000000", "an-ordinary-address", "/work/support", "[SECRET_7]")
                .doesNotContain("zebra", "walrus", "short77", "gecko", "lemur", "heron", "ss-word", "1234567");
    }
}
