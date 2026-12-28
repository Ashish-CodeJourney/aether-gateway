package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A provider's wait reaches the caller of every endpoint as a
 * {@code Retry-After} header when nobody could serve the request, and
 * {@code aether.routing.retry-after.max-wait} bounds how long the gateway
 * itself waits.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, RetryAfterWiringTest.BusyProviderType.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/retry-after-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
                "aether.security.allow-anonymous=true",
                "aether.routing.retry-after.max-wait=200ms",
                "aether.security.anonymous-ip-rps-limit=1000",
        })
@ActiveProfiles("lite")
class RetryAfterWiringTest {

    private static final Map<String, Integer> CALLS = new ConcurrentHashMap<>();

    /** Always answers 429 and asks for as many milliseconds as its model is named after; the model "ready" embeds. */
    @TestConfiguration(proxyBeanMethods = false)
    static class BusyProviderType {

        @Bean
        ProviderAdapterFactory busyType() {
            return (provider, context) -> "busy-test".equals(provider.type()) ? Optional.of(new Busy(provider.name())) : Optional.empty();
        }
    }

    private record Busy(String providerName) implements ProviderAdapter {

        private static UpstreamFailure busy(String model) {
            CALLS.merge(model, 1, Integer::sum);
            return UpstreamFailure.httpStatus(429, "busy").withRetryAfter(Optional.of(Duration.ofMillis(Long.parseLong(model))));
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return busy(request.model()).asProviderError();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> Flux.error(busy(request.model()).asStreamException())));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return "ready".equals(request.model())
                    ? new EmbeddingOutcome.Success(new com.aether.gateway.core.domain.EmbeddingResponse(request.model(),
                            java.util.List.of(new com.aether.gateway.core.domain.Embedding(0, java.util.List.of(0.1f))), 1))
                    : busy(request.model()).asEmbeddingFailure();
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meters;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(delimiter = '|', textBlock = """
            /v1/chat/completions | chat-busy            | "messages":[{"role":"user","content":"hi"}]
            /v1/chat/completions | stream-busy          | "stream":true,"messages":[{"role":"user","content":"hi"}]
            /v1/messages         | messages-busy        | "max_tokens":16,"messages":[{"role":"user","content":"hi"}]
            /v1/messages         | messages-stream-busy | "max_tokens":16,"stream":true,"messages":[{"role":"user","content":"hi"}]
            /v1/responses        | responses-busy       | "input":"hi"
            /v1/embeddings       | embeddings-busy      | "input":"hi"
            """)
    void aRequestNobodyCouldServeTellsTheCallerHowLongToWaitInWholeSecondsRoundedUp(String path, String model, String rest) throws Exception {
        HttpResponse<String> response = post(path, model, rest);

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.headers().allValues("Retry-After")).containsExactly("8");
    }

    @Test
    void aProviderIsAskedAgainOnlyWhenItsWaitIsWithinTheConfiguredLongest() throws Exception {
        String chat = "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]";
        post("/v1/chat/completions", "short-wait", chat);
        post("/v1/chat/completions", "fails-over", chat);

        assertThat(CALLS).containsEntry("50", 2).containsEntry("7506", 1);
    }

    @Test
    void aRequestThatWasServedNeverCarriesTheWaitOfAProviderThatWasNot() throws Exception {
        HttpResponse<String> response = post("/v1/chat/completions", "fails-over", "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Retry-After")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            /v1/chat/completions | fails-over            | "messages":[{"role":"user","content":"hi"}]
            /v1/embeddings       | fails-over-embeddings | "input":"hi"
            """)
    void requestsThatPassAProviderOverAreCounted(String path, String model, String rest) throws Exception {
        double before = passedOver();

        for (int request = 0; request < 10; request++) {
            post(path, model, rest);
        }

        assertThat(passedOver()).isGreaterThan(before);
    }

    private double passedOver() {
        var counter = meters.find("aether_gateway_provider_passed_over_total").tag("provider", "busy").counter();
        return counter == null ? 0 : counter.count();
    }

    private HttpResponse<String> post(String path, String model, String rest) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"" + model + "\"," + rest + "}"))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
