package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.cassette.CassetteMismatchError;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteNotFoundException;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication.OrderAssistant;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication.Orders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;

/** A Spring AI application without Aether: its model calls recorded once, then replayed with no key and no network. */
@RunsFixtures
class SpringAiCassettesTest {

    private static final String KEY = "zebra-crossing-0123456789";

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(Map<String, String> settings, Class<?> fixture) {
        Map<String, String> all = new HashMap<>(settings);
        all.put("aether.testkit.cassettes.dir", cassettes.toString());
        return Engine.run(all, fixture);
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> files = Files.walk(cassettes)) {
            return files.filter(Files::isRegularFile).sorted().toList();
        }
    }

    @Fixture
    @SpringAiCassettes
    abstract static class AsksQuestions {

        @Test
        void aToolCall(@Autowired OrderAssistant assistant, @Autowired Orders orders) {
            int before = orders.cancelled().size();

            assertThat(assistant.ask("Cancel order 42")).isEqualTo("Done: order 42 is cancelled.");

            assertThat(orders.cancelled()).hasSize(before + 1).endsWith("42");
        }

        @Test
        void aStream(@Autowired OrderAssistant assistant) {
            assertThat(assistant.stream("Tell me a story").collectList().block(Duration.ofSeconds(20)))
                    .containsSubsequence("Once ", "upon ", "a time");
        }

        @Test
        void aPlainPromptToTheModelItself(@Autowired ChatModel model) {
            ChatResponse response = model.call(new Prompt("Just say hi"));

            assertThat(response.getResult().getOutput().getText()).isEqualTo("Done: order 42 is cancelled.");
            assertThat(response.getResult().getMetadata().getFinishReason()).isEqualToIgnoringCase("stop");
            assertThat(response.getMetadata().getModel()).isEqualTo("gpt-5-mini-2026-01-01");
            assertThat(response.getMetadata().getUsage().getTotalTokens()).isEqualTo(18);
        }
    }

    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=openai", "spring.ai.openai.api-key=" + KEY, "spring.ai.openai.chat.model=gpt-5-mini"})
    @AetherCassette(value = "orders", mode = CassetteMode.RECORD)
    static class Records extends AsksQuestions {

        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(request -> {
            if (request.contains("Tell me a story")) {
                return ProviderOnASocket.streamed("Once ", "upon ", "a time");
            }
            return request.contains("Cancel order 42") && !request.contains("tool_call_id")
                    ? ProviderOnASocket.toolCall("cancelOrder", "{\"orderId\":\"42\"}")
                    : ProviderOnASocket.text("Done: order 42 is cancelled.");
        });

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.openai.base-url", PROVIDER::baseUrl);
        }
    }

    @SpringBootTest(classes = OrderAssistantApplication.class, properties = {
            "spring.ai.model.chat=openai", "spring.ai.openai.chat.model=gpt-5-mini", "spring.ai.openai.base-url=http://localhost:1/v1"})
    @AetherCassette("orders")
    static class ReplaysWithoutAKey extends AsksQuestions {
    }

    @Test
    void aChatAStreamAndAToolCallAreRecordedOnceAndReplayedWithNoNetworkAndNoKey() throws IOException {
        assertThat(failures(run(Map.of(), Records.class))).isEmpty();
        Records.PROVIDER.close();
        assertThat(Records.PROVIDER.received()).hasSize(4)
                .allSatisfy(request -> assertThat(request.authorization()).isEqualTo("Bearer " + KEY));
        assertThat(files()).extracting(file -> cassettes.relativize(file).toString().replace('\\', '/')).containsExactly(
                "orders/aPlainPromptToTheModelItself.json", "orders/aStream.json", "orders/aToolCall.json");
        for (Path file : files()) {
            assertThat(Files.readString(file)).doesNotContain(KEY, "Bearer");
        }

        EngineExecutionResults replayed = run(Map.of(), ReplaysWithoutAKey.class);

        assertThat(failures(replayed)).isEmpty();
        replayed.testEvents().assertStatistics(stats -> stats.succeeded(3));
    }

    /** The application's own model, which counts how often it is really asked. */
    static final class CountedModel implements ChatModel {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ChatResponse call(Prompt prompt) {
            calls.incrementAndGet();
            String question = prompt.getContents();
            if (question.contains("break")) {
                throw new IllegalStateException("the model is down");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("live answer to " + question + " with " + KEY))));
        }
    }

    static final CountedModel LIVE_NEVER_ASKED = new CountedModel();
    static final CountedModel LIVE = new CountedModel();

    @TestConfiguration(proxyBeanMethods = false)
    static class ModelNeverAsked {
        @Bean
        ChatModel neverAsked() {
            return LIVE_NEVER_ASKED;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnModel {
        @Bean
        ChatModel ownModel() {
            return LIVE;
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, ModelNeverAsked.class})
    @SpringAiCassettes
    static class AsksWithoutARecording {
        @Test
        void asks(@Autowired ChatModel model) {
            model.call("hello");
        }
    }

    @Test
    void nothingIsRecordedUnlessAskedFor() throws IOException {
        assertThat(onlyFailure(run(Map.of(), AsksWithoutARecording.class))).isInstanceOf(CassetteNotFoundException.class)
                .hasMessageStartingWith("No cassette \"SpringAiCassettesTest.AsksWithoutARecording/asks\"")
                .hasMessageContaining("-Daether.testkit.mode=record");
        assertThat(LIVE_NEVER_ASKED.calls).hasValue(0);
        assertThat(files()).isEmpty();
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class}, properties = "crm.password=" + KEY)
    @SpringAiCassettes
    static class AsksItsOwnModel {
        @Test
        @AetherCassette("own")
        void asks(@Autowired ChatModel model) {
            assertThat(model.call("When do you open? I am " + KEY)).startsWith("live answer to When do you open?");
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class}, properties = "crm.password=" + KEY)
    @SpringAiCassettes
    static class AsksSomethingElse {
        @Test
        @AetherCassette("own")
        void catchesWhatGoesWrong(@Autowired ChatModel model) {
            try {
                model.call("When do you close?");
            } catch (Throwable everything) {
                // what an application's catch-all does
            }
        }
    }

    @Test
    void aRequestThatWasNotRecordedFailsWithWhatWasAskedAndWhatIsRecorded() throws IOException {
        assertThat(failures(run(Map.of("aether.testkit.mode", "record"), AsksItsOwnModel.class))).isEmpty();
        assertThat(Files.readString(cassettes.resolve("own.json"))).contains("live answer to", "[SECRET_1]").doesNotContain(KEY);
        int asked = LIVE.calls.get();

        assertThat(failures(run(Map.of(), AsksItsOwnModel.class))).isEmpty();
        Throwable failure = onlyFailure(run(Map.of(), AsksSomethingElse.class));

        assertThat(failure).hasMessageContaining("A request matched no recording in the cassette, and the test did not fail on it.")
                .hasMessageContaining("When do you open?").hasMessageContaining("When do you close?")
                .hasCauseInstanceOf(CassetteMismatchError.class);
        assertThat(LIVE.calls).hasValue(asked);
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class})
    @SpringAiCassettes
    abstract static class AsksWithAPenalty {

        void ask(ChatModel model, double penalty) {
            model.call(new Prompt("Tell me more", ChatOptions.builder().model("some-model").temperature(0.2).topP(0.9).topK(5).maxTokens(100)
                    .stopSequences(List.of("END")).frequencyPenalty(penalty).presencePenalty(0.25).build()));
        }
    }

    static class AsksWithAPenaltyOfAHalf extends AsksWithAPenalty {
        @Test
        @AetherCassette("penalties")
        void asks(@Autowired ChatModel model) {
            ask(model, 0.5);
        }
    }

    static class AsksWithAPenaltyOfOne extends AsksWithAPenalty {
        @Test
        @AetherCassette("penalties")
        void asks(@Autowired ChatModel model) {
            ask(model, 1);
        }
    }

    @Test
    void everyPortableOptionIsRecordedAndCompared() throws IOException {
        assertThat(failures(run(Map.of("aether.testkit.mode", "record"), AsksWithAPenaltyOfAHalf.class))).isEmpty();
        assertThat(Files.readString(cassettes.resolve("penalties.json"))).contains("some-model", "\"temperature\": 0.2", "\"topP\": 0.9",
                "\"topK\": 5", "\"maxTokens\": 100", "\"END\"", "\"frequencyPenalty\": 0.5", "\"presencePenalty\": 0.25");
        assertThat(failures(run(Map.of(), AsksWithAPenaltyOfAHalf.class))).isEmpty();

        assertThat(onlyFailure(run(Map.of(), AsksWithAPenaltyOfOne.class))).isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("frequencyPenalty");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class})
    @SpringAiCassettes
    static class MeetsAFailure {
        @Test
        void copes(@Autowired ChatModel model) {
            try {
                model.call("break");
            } catch (IllegalStateException expected) {
                // the application copes
            }
        }
    }

    @Test
    void aLiveCallThatFailedIsNotRecordedAsIfItHadNot() throws IOException {
        assertThat(onlyFailure(run(Map.of("aether.testkit.mode", "record"), MeetsAFailure.class)))
                .hasMessageStartingWith("The cassette was not written: a live model call failed")
                .hasMessageContaining("the model is down")
                .hasMessageContaining("This context was started to replay, with stand-in API keys.");
        assertThat(files()).isEmpty();
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class})
    @SpringAiCassettes
    static class WantsAGateway {
        @Test
        @AetherCassette("own")
        void wantsIt(AetherTestGateway gateway) {
        }
    }

    @Test
    void thereIsNoGatewayToTake() {
        assertThat(onlyFailure(run(Map.of("aether.testkit.mode", "record"), WantsAGateway.class)))
                .hasMessageContaining("With @SpringAiCassettes there is no AetherTestGateway");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, OwnModel.class}, properties = "spring.ai.openai.api-key=" + KEY)
    @SpringAiCassettes
    static class LooksAtItsKey {
        @Test
        @AetherCassette("own")
        void looks(@Autowired Environment environment) {
            assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo(StandInApiKeys.VALUE);
        }
    }

    @Test
    void aReplayingApplicationHoldsNoRealKeyEvenOnAMachineThatHasOne() {
        run(Map.of("aether.testkit.mode", "record"), AsksItsOwnModel.class);

        assertThat(failures(run(Map.of(), LooksAtItsKey.class))).isEmpty();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CI", matches = "true")
    void aCiRunRefusesToRecord() throws IOException {
        assertThat(onlyFailure(run(Map.of("aether.testkit.mode", "record", "aether.testkit.record-in-ci", "false"), AsksItsOwnModel.class)))
                .hasMessageContaining("a CI run must only replay");
        assertThat(files()).isEmpty();
    }
}
