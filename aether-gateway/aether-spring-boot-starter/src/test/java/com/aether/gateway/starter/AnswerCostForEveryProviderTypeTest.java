package com.aether.gateway.starter;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimate;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Flow;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whatever type of provider answered, the answer itself says which
 * provider it was, the model it was called with and the tokens it used,
 * and can be priced from that, streamed or not. A built-in type added
 * without a row here fails the first test.
 */
class AnswerCostForEveryProviderTypeTest {

    private static final String MODEL = "the-routed-model";
    private static final Usage USED = Usage.of(WireStandIns.PROMPT_TOKENS, WireStandIns.COMPLETION_TOKENS);

    /** The settings each provider needs besides its type; the names are the types, with one more row for Vertex's other publisher. */
    private static final Map<String, String> PROVIDERS = providers();

    private static Map<String, String> providers() {
        Map<String, String> settings = new TreeMap<>();
        Stream.of("mock", "openai", "openai-compatible", "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere",
                        "ollama", "gemini", "anthropic")
                .forEach(type -> settings.put(type, "type: " + type + ", baseUrl: BASE"));
        settings.put("echo", "type: echo");
        settings.put("azure-openai", "type: azure-openai, endpoint: BASE");
        settings.put("bedrock", "type: bedrock, region: us-east-1, baseUrl: BASE");
        settings.put("bedrock-converse", "type: bedrock-converse, region: us-east-1, baseUrl: BASE");
        settings.put("vertex", "type: vertex, region: us-central1, project: p1, credentials: default, baseUrl: BASE");
        settings.put("vertex-gemini", "type: vertex, publisher: google, region: us-central1, project: p1, credentials: default, baseUrl: BASE");
        return settings;
    }

    @TempDir
    Path dir;

    private interface Check {
        void on(ChatCompletionUseCase chat, ChatStreamUseCase stream, CostEstimator costs) throws Exception;
    }

    @Test
    void everyBuiltInProviderTypeIsCovered() {
        assertThat(PROVIDERS.keySet().stream().filter(BuiltInProviderTypes::contains).collect(Collectors.toCollection(TreeSet::new)))
                .containsExactlyElementsOf(BuiltInProviderTypes.sorted());
    }

    @TestFactory
    Stream<DynamicTest> aCompletionSaysWhoServedItWithWhichModelAndWhatItUsed() {
        return PROVIDERS.keySet().stream().map(provider -> DynamicTest.dynamicTest(provider, () -> withStarter((chat, stream, costs) -> {
            ProviderResponse response = chat.complete(request(provider, false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo(provider);
                assertThat(completion.servedModel()).isEqualTo(MODEL);
                assertThat(completion.cacheHit()).isFalse();
                assertUsage(provider, completion.response().usage());
                assertPriced(costs.estimate(completion), completion.response().usage());
            });
        })));
    }

    @TestFactory
    Stream<DynamicTest> aStreamSaysWhoServedItWithWhichModelAndWhatItUsedOnceItHasEnded() {
        return PROVIDERS.keySet().stream().map(provider -> DynamicTest.dynamicTest(provider, () -> withStarter((chat, streams, costs) -> {
            Flow.Publisher<StreamChunk> stream = streams.stream(request(provider, true));
            JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(20));

            StreamAttribution served = AttributedStream.attributionOf(stream).orElseThrow();
            assertThat(served.servedByProvider()).isEqualTo(provider);
            assertThat(served.servedModel()).isEqualTo(MODEL);
            assertThat(served.cacheHit()).isFalse();
            assertThat(served.usage()).as("usage of a stream from " + provider).isPresent();
            assertUsage(provider, served.usage().orElseThrow());
            assertPriced(costs.estimate(stream), served.usage().orElseThrow());
        })));
    }

    /** The echo provider answers in-process and estimates its own tokens. */
    private static void assertUsage(String provider, Usage usage) {
        if ("echo".equals(provider)) {
            assertThat(usage.totalTokens()).isPositive();
        } else {
            assertThat(usage).isEqualTo(USED);
        }
    }

    /** One dollar per million tokens in, two per million out: see {@link #withStarter}. */
    private static void assertPriced(CostEstimate cost, Usage usage) {
        assertThat(cost.amountUsd()).hasValueSatisfying(usd -> assertThat(usd.doubleValue())
                .isCloseTo((usage.promptTokens() + 2.0 * usage.completionTokens()) / 1_000_000, org.assertj.core.data.Offset.offset(1e-12)));
    }

    private static ChatCompletionRequest request(String provider, boolean stream) {
        return new ChatCompletionRequest("route-to-" + provider, List.of(new ChatMessage("user", "hello")), stream);
    }

    private void withStarter(Check check) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new WireStandIns());
            server.start();
            String baseUrl = "http://localhost:" + server.getPort();
            Path routing = Files.writeString(dir.resolve("routing.yaml"), routing(baseUrl));
            Path prices = Files.writeString(dir.resolve("prices.yaml"), """
                    models:
                      - { provider: "*", model: %s, inputPricePerMillion: 1.00, outputPricePerMillion: 2.00 }
                    """.formatted(MODEL));

            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                    .withPropertyValues("aether.routing.location=file:" + routing, "aether.cost-model.location=file:" + prices,
                            "aether.security.allowed-provider-hosts=localhost")
                    .withBean(ProviderAdapterContext.class, () -> ProviderAdapterResolver.systemContext()
                            .withUserHome(dir.resolve("empty-home"))
                            .withEnvironment(Map.of("AWS_ACCESS_KEY_ID", "AKID", "AWS_SECRET_ACCESS_KEY", "secret",
                                    "AZURE_OPENAI_API_KEY", "key", "GCE_METADATA_HOST", "localhost:" + server.getPort())))
                    .run(context -> check.on(context.getBean(ChatCompletionUseCase.class), context.getBean(ChatStreamUseCase.class),
                            context.getBean(CostEstimator.class)));
        }
    }

    private static String routing(String baseUrl) {
        String providers = PROVIDERS.entrySet().stream()
                .map(provider -> "  " + provider.getKey() + ": { " + provider.getValue().replace("BASE", baseUrl) + " }")
                .collect(Collectors.joining("\n"));
        String routes = PROVIDERS.keySet().stream()
                .map(name -> "  - { alias: route-to-" + name + ", chain: [ { provider: " + name + ", model: " + MODEL + " } ] }")
                .collect(Collectors.joining("\n"));
        return "providers:\n" + providers + "\nroutes:\n" + routes + "\n";
    }
}
