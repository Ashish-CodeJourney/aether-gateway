package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.resilience.CredentialWatch;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.RoutingOnATestClock;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A provider that could not be built when the gateway started is built by
 * the first request that needs it, and only then is known which
 * parameters it ignores. That request is answered as any later one is:
 * finding out is no failure of the provider.
 */
class ParametersOfAProviderBuiltByTheRequestTest {

    private static final String ROUTING = """
            providers:
              primary: { type: openai, baseUrl: "https://models.example.test/v1", apiKeyEnvVar: MODELS_KEY }
              fallback: { type: echo }
              keyless: { type: echo }
            routes:
              - alias: single
                chain: [ { provider: primary, model: m } ]
              - alias: chain
                chain: [ { provider: primary, model: m }, { provider: fallback, model: m } ]
              - alias: keyless-first
                chain: [ { provider: keyless, model: m }, { provider: primary, model: m } ]
            """;

    private record Answering(String providerName, Set<RequestParameter> ignores, AtomicInteger calls) implements ProviderAdapter {

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, "m",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
                calls.incrementAndGet();
                return Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true));
            }));
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return request.options().seed() == null ? Set.of() : ignores;
        }
    }

    private record Scenario(String route, boolean streamed, boolean strict, int retries) {

        @Override
        public String toString() {
            return route + (streamed ? ", streamed" : ", not streamed") + (strict ? ", strict" : ", not strict") + ", retries " + retries;
        }
    }

    static Stream<Scenario> scenarios() {
        return Stream.of("single", "chain").flatMap(route -> Stream.of(false, true).flatMap(streamed -> Stream.of(false, true)
                .flatMap(strict -> Stream.of(0, 1).map(retries -> new Scenario(route, streamed, strict, retries)))));
    }

    /** The whole gateway behind one endpoint, with a primary provider that can be built only now. */
    private final class Gateway {
        private final AtomicInteger primaryCalls = new AtomicInteger();
        private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        private final WebTestClient client;

        private Gateway(int retries) throws IOException {
            AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2027-01-01T00:00:00Z"));
            AtomicBoolean resolves = new AtomicBoolean();
            RoutingPolicyRepository repository = new RoutingPolicyRepository(Files.writeString(dir.resolve("routing.yaml"), ROUTING), provider -> {
                if (provider.name().equals("fallback")) {
                    return new Answering("fallback", Set.of(), new AtomicInteger());
                }
                if (provider.name().equals("keyless")) {
                    return new CredentialsMissingProviderAdapter("keyless");
                }
                if (!resolves.get()) {
                    throw RoutingOnATestClock.tokenHostNotResolved();
                }
                return new Answering("primary", Set.of(RequestParameter.SEED), primaryCalls);
            }, RoutingOnATestClock.options(now::get));
            resolves.set(true);
            now.updateAndGet(instant -> instant.plus(Duration.ofSeconds(31)));
            RoutingSource routing = new CredentialWatch(repository, refusal -> { });
            ResilientRouter router = new ResilientRouter(routing, breakers, BulkheadRegistry.ofDefaults(), new RetryBackoff(1, 2), retries,
                    UpstreamTimeouts.DEFAULTS, null);
            IpRateLimitPort ipRateLimit = mock(IpRateLimitPort.class);
            when(ipRateLimit.tryConsume(anyString())).thenReturn(true);
            CachePort cache = mock(CachePort.class);
            when(cache.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
            client = WebTestClient.bindToController(new ChatCompletionController(
                    router, router, mock(ApiKeyLookupPort.class), mock(QuotaPort.class), ipRateLimit, mock(TokenEstimator.class), cache,
                    routing, mock(MetricsPort.class), mock(RequestLogPort.class), mock(CostModelPort.class), mock(PromptRegistryPort.class),
                    keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(), true,
                    0.94, TestSessionGates.unguarded(), operation -> { })).build();
        }

        private WebTestClient.ResponseSpec ask(Scenario scenario) {
            var request = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON);
            if (scenario.strict()) {
                request.header("X-Aether-Strict-Parameters", "true");
            }
            return request.bodyValue("{\"model\":\"" + scenario.route() + "\",\"stream\":" + scenario.streamed()
                    + ",\"seed\":7,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}").exchange();
        }

        private CircuitBreaker.Metrics breakerOfThePrimary() {
            return breakers.circuitBreaker("primary:m").getMetrics();
        }
    }

    @TempDir
    Path dir;

    private static String bodyOf(WebTestClient.ResponseSpec response) {
        return String.join("", response.returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(20)));
    }

    @ParameterizedTest
    @MethodSource("scenarios")
    void theRequestThatBuildsTheProviderIsAnsweredAsTheNextOneIs(Scenario scenario) throws IOException {
        Gateway gateway = new Gateway(scenario.retries());

        for (int request = 1; request <= 2; request++) {
            WebTestClient.ResponseSpec response = gateway.ask(scenario);

            if (!scenario.strict()) {
                response.expectStatus().isOk()
                        .expectHeader().valueEquals("X-Aether-Ignored-Parameters", "seed")
                        .expectHeader().valueEquals("X-Aether-Attempts", "1")
                        .expectHeader().valueEquals("X-Aether-Failover-Chain", "primary");
                assertThat(bodyOf(response)).contains("hi");
                assertThat(gateway.primaryCalls).hasValue(request);
                assertThat(gateway.breakerOfThePrimary().getNumberOfSuccessfulCalls()).isEqualTo(request);
            } else if (scenario.route().equals("chain")) {
                response.expectStatus().isOk()
                        .expectHeader().doesNotExist("X-Aether-Ignored-Parameters")
                        .expectHeader().valueEquals("X-Aether-Attempts", "1")
                        .expectHeader().valueEquals("X-Aether-Failover-Chain", "fallback");
                assertThat(bodyOf(response)).contains("hi");
            } else {
                response.expectStatus().isBadRequest()
                        .expectHeader().valueEquals("X-Aether-Attempts", "0")
                        .expectHeader().doesNotExist("X-Aether-Failover-Chain");
                assertThat(bodyOf(response)).contains("unsupported_parameter", "Strict parameters", "(primary: seed)");
            }
            if (scenario.strict()) {
                assertThat(gateway.primaryCalls).hasValue(0);
                assertThat(gateway.breakerOfThePrimary().getNumberOfBufferedCalls()).as("nothing was held against it").isZero();
            }
            assertThat(gateway.breakerOfThePrimary().getNumberOfFailedCalls()).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theRequestThatBuildsAProviderItMayNotBeSentToIsToldWhatTheOthersInTheChainLacked(boolean streamed) throws IOException {
        Gateway gateway = new Gateway(1);

        for (int request = 1; request <= 2; request++) {
            WebTestClient.ResponseSpec response = gateway.ask(new Scenario("keyless-first", streamed, true, 1));

            response.expectStatus().isUnauthorized()
                    .expectHeader().valueEquals("X-Aether-Attempts", "0")
                    .expectHeader().valueEquals("X-Aether-Failover-Chain", "keyless");
            assertThat(bodyOf(response)).as("request %d", request).contains("provider_credentials_missing");
            assertThat(gateway.primaryCalls).hasValue(0);
        }
    }
}
