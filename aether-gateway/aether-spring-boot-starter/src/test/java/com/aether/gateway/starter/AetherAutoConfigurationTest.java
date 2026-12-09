package com.aether.gateway.starter;

import com.aether.gateway.cache.inmemory.InMemoryExactMatchCache;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.inmemory.InMemoryRequestLog;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AetherAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class));

    @TempDir
    Path tempDir;

    @Test
    void failsOverToTheSecondProviderWhenTheFirstKeepsFailing() throws IOException {
        try (MockWebServer primary = new MockWebServer(); MockWebServer fallback = new MockWebServer()) {
            List.of(1, 2, 3, 4).forEach(i -> primary.enqueue(error()));
            fallback.enqueue(completion("served by fallback"));
            Path routing = writeRouting(primary, fallback);

            runner.withPropertyValues("aether.routing.location=file:" + routing)
                    .run(context -> {
                        ProviderResponse response = context.getBean(ChatCompletionUseCase.class).complete(chat("smart"));

                        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                            assertThat(completion.servedByProvider()).isEqualTo("fallback");
                            assertThat(completion.response().choices().getFirst().message().content())
                                    .isEqualTo("served by fallback");
                        });
                    });
        }
    }

    @Test
    void streamsCompletionsFromAnHttpProvider() throws IOException {
        try (MockWebServer primary = new MockWebServer(); MockWebServer fallback = new MockWebServer()) {
            primary.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                    data: {"id":"s-1","object":"chat.completion.chunk","created":1700000000,"model":"m1","choices":[{"index":0,"delta":{"content":"streamed"},"finish_reason":null}]}

                    data: {"id":"s-1","object":"chat.completion.chunk","created":1700000000,"model":"m1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                    data: [DONE]

                    """));
            Path routing = writeRouting(primary, fallback);

            runner.withPropertyValues("aether.routing.location=file:" + routing)
                    .run(context -> {
                        List<ProviderResponse.StreamChunk> chunks = Flux.from(JdkFlowAdapter.flowPublisherToFlux(
                                        context.getBean(ChatStreamUseCase.class).stream(chat("smart"))))
                                .collectList()
                                .block(Duration.ofSeconds(10));

                        assertThat(chunks).extracting(ProviderResponse.StreamChunk::deltaContent).contains("streamed");
                    });
        }
    }

    @Test
    void readsRoutingYamlFromTheClasspathByDefault() {
        runner.run(context -> {
            ProviderResponse response = context.getBean(ChatCompletionUseCase.class).complete(chat("echo"));

            assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
            assertThat(context).hasSingleBean(ChatStreamUseCase.class).hasSingleBean(EmbeddingUseCase.class);
        });
    }

    @Test
    void wiresInMemoryAdaptersByDefault() {
        runner.run(context -> assertThat(context)
                .getBean(CachePort.class).isInstanceOf(InMemoryExactMatchCache.class));
        runner.run(context -> assertThat(context)
                .getBean(QuotaPort.class).isInstanceOf(InMemoryQuotaAdapter.class));
        runner.run(context -> assertThat(context)
                .getBean(RequestLogPort.class).isInstanceOf(InMemoryRequestLog.class));
    }

    @Test
    void backsOffWhenTheApplicationDefinesItsOwnCache() {
        CachePort own = new InMemoryExactMatchCache(1, 1024, InstantSource.system());

        runner.withBean(CachePort.class, () -> own)
                .run(context -> assertThat(context.getBean(CachePort.class)).isSameAs(own));
    }

    @Test
    void loadsTheCostModelWhenALocationIsConfigured() {
        runner.withPropertyValues("aether.cost-model.location=classpath:cost-model.yaml")
                .run(context -> assertThat(context.getBean(CostModelPort.class).pricingFor("echo", "echo-1"))
                        .hasValueSatisfying(pricing -> assertThat(pricing.inputPricePerMillion())
                                .isEqualByComparingTo(new BigDecimal("0.50"))));
    }

    @Test
    void hasNoCostModelWithoutALocation() {
        runner.run(context -> assertThat(context).doesNotHaveBean(CostModelPort.class));
    }

    private Path writeRouting(MockWebServer primary, MockWebServer fallback) throws IOException {
        return Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  primary:
                    baseUrl: %s
                  fallback:
                    baseUrl: %s
                routes:
                  - alias: smart
                    chain:
                      - provider: primary
                        model: m1
                      - provider: fallback
                        model: m2
                """.formatted(baseUrl(primary), baseUrl(fallback)));
    }

    private static final String MASTER_KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=";

    @Test
    void aProviderReferencingAStoredCredentialCallsUpstreamWithItAndPicksUpARotation() throws Exception {
        try (MockWebServer upstream = new MockWebServer()) {
            upstream.enqueue(completion("first"));
            upstream.enqueue(completion("second"));
            Path routing = Files.writeString(tempDir.resolve("routing-credentials.yaml"), """
                    providers:
                      team-a:
                        type: openai-compatible
                        baseUrl: %s
                        credentialsRef: team-a-key
                    routes:
                      - alias: smart
                        chain:
                          - provider: team-a
                            model: m1
                    """.formatted(baseUrl(upstream)));

            runner.withPropertyValues("aether.routing.location=file:" + routing, "aether.credentials.master-key=" + MASTER_KEY)
                    .run(context -> {
                        var vault = context.getBean(com.aether.gateway.core.domain.credentials.ProviderCredentialVault.class);
                        vault.create("team-a-key", "sk-stored-one");
                        context.getBean(ChatCompletionUseCase.class).complete(chat("smart"));
                        vault.rotate("team-a-key", "sk-stored-two");
                        context.getBean(ChatCompletionUseCase.class).complete(chat("smart"));

                        assertThat(upstream.takeRequest().getHeader("Authorization")).isEqualTo("Bearer sk-stored-one");
                        assertThat(upstream.takeRequest().getHeader("Authorization")).isEqualTo("Bearer sk-stored-two");
                    });
        }
    }

    @Test
    void withoutAMasterKeyTheCredentialVaultIsPresentButDisabled() {
        runner.run(context -> assertThat(context.getBean(com.aether.gateway.core.domain.credentials.ProviderCredentialVault.class)
                .enabled()).isFalse());
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    private static ChatCompletionRequest chat(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hello")), false);
    }

    private static MockResponse error() {
        return new MockResponse().setResponseCode(503).setHeader("Content-Type", "application/json")
                .setBody("{\"title\":\"unavailable\"}");
    }

    private static MockResponse completion(String content) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""
                {"id":"c-1","object":"chat.completion","created":1700000000,"model":"m2",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1,"completion_tokens":3,"total_tokens":4}}
                """.formatted(content));
    }
}
