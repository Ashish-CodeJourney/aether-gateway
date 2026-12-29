package com.aether.gateway.proxy.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failures a provider can answer with that are not the usual ones, seen
 * by a client of each endpoint: a status HTTP has no name for, blocked
 * content, an answer that fails part-way and a refused provider key.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, ProviderFailureEdgeCasesTest.FailingProviderType.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/failure-edge-cases-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
                "aether.security.allow-anonymous=true",
                "aether.security.anonymous-ip-rps-limit=1000",
        })
@ActiveProfiles("lite")
@ExtendWith(OutputCaptureExtension.class)
class ProviderFailureEdgeCasesTest {

    private static final String CHAT = "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]";
    private static final String STREAMED = "\"stream\":true," + CHAT;

    /** Fails in the way its model is named after. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FailingProviderType {

        @Bean
        ProviderAdapterFactory failingType() {
            return (provider, context) -> "failing-test".equals(provider.type()) ? Optional.of(new Failing(provider.name())) : Optional.empty();
        }
    }

    private record Failing(String providerName) implements ProviderAdapter {

        private static UpstreamFailure failure(String model) {
            return "filtered".equals(model)
                    ? UpstreamFailure.contentFiltered(Optional.of("violence"))
                    : UpstreamFailure.httpStatus(Integer.parseInt(model), "key sk-secret").withProviderCode(Optional.of("permission_error"));
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return failure(request.model()).asProviderError();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher("filtered-late".equals(request.model())
                    ? Flux.just(new ProviderResponse.StreamChunk("s", 0, "Hel", false)).concatWith(Flux.error(failure("filtered").asStreamException()))
                    : Flux.error(failure(request.model()).asStreamException()));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return failure(request.model()).asEmbeddingFailure();
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MeterRegistry meters;

    private final HttpClient http = HttpClient.newHttpClient();

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(delimiter = '|', textBlock = """
            /v1/chat/completions | "messages":[{"role":"user","content":"hi"}]
            /v1/chat/completions | "stream":true,"messages":[{"role":"user","content":"hi"}]
            /v1/messages         | "max_tokens":16,"messages":[{"role":"user","content":"hi"}]
            /v1/messages         | "max_tokens":16,"stream":true,"messages":[{"role":"user","content":"hi"}]
            /v1/responses        | "input":"hi"
            /v1/embeddings       | "input":"hi"
            """)
    void aStatusHttpHasNoNameForAndBlockedContentReachTheClientAsTheyAre(String path, String rest) throws Exception {
        HttpResponse<String> unnamed = post(path, "unnamed-status", rest);
        HttpResponse<String> filtered = post(path, "filtered", rest);

        assertThat(unnamed.statusCode()).isEqualTo(499);
        assertThat(filtered.statusCode()).isEqualTo(400);
        assertThat(filtered.body()).contains("violence");
    }

    @ParameterizedTest
    @ValueSource(strings = {CHAT, STREAMED})
    void blockedContentHasTheSameCodeStreamedOrNot(String rest) throws Exception {
        assertThat(post("/v1/chat/completions", "filtered", rest).body()).contains("content_filtered");
    }

    @Test
    void contentBlockedPartWayEndsTheStreamWithTheErrorEvent() throws Exception {
        HttpResponse<String> response = post("/v1/chat/completions", "filtered-late", STREAMED);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Hel", "\"error\"", "content_filtered").doesNotContain("[DONE]");
    }

    @Test
    void aRefusedProviderKeyIsLoudForTheOperatorAndSilentForTheClient(CapturedOutput log) throws Exception {
        double before = refusals();

        HttpResponse<String> served = post("/v1/chat/completions", "refused-key", CHAT);

        assertThat(served.statusCode()).isEqualTo(502);
        assertThat(served.body()).contains("no_healthy_provider").doesNotContain("sk-secret", "provider_auth_failed", "permission_error");
        assertThat(refusals() - before).isEqualTo(1.0);
        assertThat(log.getOut()).contains("ERROR").contains("'failing' refused the gateway's credentials (status 403, permission_error)").doesNotContain("sk-secret");
    }

    private double refusals() {
        return Optional.ofNullable(meters.find("aether_gateway_provider_auth_failures_total").tag("provider", "failing").counter())
                .map(Counter::count).orElse(0.0);
    }

    private HttpResponse<String> post(String path, String model, String rest) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"" + model + "\"," + rest + "}"))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
