package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.providers.azure.AzureCredential;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiSettings;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.cloudauth.Expiring;
import com.aether.gateway.providers.cloudauth.RefreshingCache;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Hooks;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fetching a cloud credential is part of the attempt it is fetched for:
 * it is held to the attempt's limits and is given up on with it. Every
 * provider type that fetches credentials over the network is held to
 * the same rule, on the real routers and the real adapters.
 */
class SlowCredentialSourceTest {

    private static final String PRIMARY = "primary";
    private static final String FALLBACK = "fallback";
    private static final Duration FIRST_CHUNK_LIMIT = Duration.ofMillis(250);
    private static final Duration FETCH = Duration.ofSeconds(3);
    private static final Duration WELL_WITHIN_A_TEST = Duration.ofSeconds(10);
    /** Nothing listens here, and nothing should be called: every test ends while credentials are being fetched. */
    private static final String UNUSED_URL = "http://127.0.0.1:1";

    enum CloudProvider {
        BEDROCK {
            @Override
            ProviderAdapter with(Supplier<String> credentials) {
                return new BedrockAdapter(bedrock(credentials), Clock.systemUTC(), RestClient.builder(), WebClient.builder());
            }
        },
        BEDROCK_CONVERSE {
            @Override
            ProviderAdapter with(Supplier<String> credentials) {
                return new BedrockConverseAdapter(bedrock(credentials), Clock.systemUTC(), RestClient.builder(), WebClient.builder());
            }
        },
        VERTEX_ANTHROPIC {
            @Override
            ProviderAdapter with(Supplier<String> credentials) {
                return vertex(credentials, VertexPublisher.ANTHROPIC);
            }
        },
        VERTEX_GEMINI {
            @Override
            ProviderAdapter with(Supplier<String> credentials) {
                return vertex(credentials, VertexPublisher.GOOGLE);
            }
        },
        AZURE_ENTRA {
            @Override
            ProviderAdapter with(Supplier<String> credentials) {
                AzureCredential entra = headers -> headers.setBearerAuth(credentials.get());
                return new AzureOpenAiAdapter(new AzureOpenAiSettings(PRIMARY, UNUSED_URL, null, Map.of()), entra,
                        RestClient.builder(), WebClient.builder());
            }
        };

        abstract ProviderAdapter with(Supplier<String> credentials);

        private static BedrockSettings bedrock(Supplier<String> credentials) {
            return new BedrockSettings(PRIMARY, UNUSED_URL, "us-east-1",
                    () -> Optional.of(new AwsCredentials(credentials.get(), "secret", null)), 100);
        }

        private static ProviderAdapter vertex(Supplier<String> credentials, VertexPublisher publisher) {
            return new VertexAdapter(new VertexSettings(PRIMARY, UNUSED_URL, "project", "region", 100, publisher),
                    credentials::get, RestClient.builder(), WebClient.builder());
        }
    }

    /** A credential source that takes its time, behind the cache every cloud provider keeps its credentials in. */
    private static final class SlowSource {
        private final AtomicInteger started = new AtomicInteger();
        private final AtomicInteger givenUpOn = new AtomicInteger();
        private final RefreshingCache<String> cache = RefreshingCache.of(this::fetch, Clock.systemUTC());

        private Expiring<String> fetch() {
            started.incrementAndGet();
            try {
                Thread.sleep(FETCH);
            } catch (InterruptedException e) {
                givenUpOn.incrementAndGet();
                Thread.currentThread().interrupt();
                throw new IllegalStateException("the connection was closed by the interrupt", e);
            }
            return Expiring.never("credential");
        }
    }

    private record Chain(Map<String, ProviderAdapter> adapters) implements RoutingSource {
        private RouteConfig route() {
            return new RouteConfig("alias", List.of(new ChainMember(PRIMARY, "m", null), new ChainMember(FALLBACK, "m", null)));
        }

        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return Optional.of(route());
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            return Optional.ofNullable(adapters.get(providerName));
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return Map.of("alias", route());
        }
    }

    private static final class Gateway {
        private final SlowSource source = new SlowSource();
        private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        private final BulkheadRegistry bulkheads = BulkheadRegistry.ofDefaults();
        private final List<String> outcomes = new CopyOnWriteArrayList<>();
        private final ProviderAttemptObserver observer = attempt -> outcome -> outcomes.add(attempt.provider() + " " + outcome);
        private final RoutingSource routing;

        private Gateway(CloudProvider provider) {
            routing = new Chain(Map.of(PRIMARY, provider.with(source.cache), FALLBACK, new EchoProviderAdapter(FALLBACK)));
        }

        ResilientRouter router(UpstreamTimeouts limits) {
            return new ResilientRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), 1, limits, null);
        }

        ResilientRouter routerOnAClockOfItsOwn() {
            return new ResilientRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), 1, UpstreamTimeouts.DEFAULTS, null, () -> 0L);
        }

        void assertNothingIsHeldAgainstTheProvider() throws InterruptedException {
            CircuitBreaker.Metrics breaker = breakers.circuitBreaker(PRIMARY + ":m").getMetrics();
            assertThat(breaker.getNumberOfFailedCalls()).as("failures on the breaker").isZero();
            assertThat(breaker.getNumberOfSuccessfulCalls()).as("successes on the breaker").isZero();
            var slots = bulkheads.bulkhead(PRIMARY).getMetrics();
            await("the provider's bulkhead slot is back", () -> slots.getAvailableConcurrentCalls() == slots.getMaxAllowedConcurrentCalls());
        }
    }

    private static ChatCompletionRequest chat(boolean stream) {
        return new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), stream);
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WELL_WITHIN_A_TEST.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    @ParameterizedTest
    @EnumSource
    void aStreamWhoseCredentialsAreSlowIsCutAtTheFirstChunkLimitAndFailsOver(CloudProvider provider) throws InterruptedException {
        Gateway gateway = new Gateway(provider);
        ResilientRouter router = gateway.router(UpstreamTimeouts.DEFAULTS.with(
                TimeoutOverrides.of(Map.of(UpstreamLimit.FIRST_CHUNK, FIRST_CHUNK_LIMIT))));
        long started = System.nanoTime();

        List<ProviderResponse.StreamChunk> chunks = JdkFlowAdapter.flowPublisherToFlux(router.stream(chat(true), gateway.observer))
                .collectList().block(WELL_WITHIN_A_TEST);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(FIRST_CHUNK_LIMIT, FETCH.minusMillis(500));
        assertThat(chunks).isNotEmpty();
        assertThat(gateway.outcomes).satisfiesExactly(
                primary -> assertThat(primary).startsWith(PRIMARY).contains("provider_timeout"),
                fallback -> assertThat(fallback).startsWith(FALLBACK));
        await("the fetch is given up on", () -> gateway.source.givenUpOn.get() == 1);
    }

    @ParameterizedTest
    @EnumSource
    void aCallerInterruptedWhileAStreamsCredentialsAreFetchedHoldsNothingAgainstTheProvider(CloudProvider provider) throws InterruptedException {
        List<Throwable> dropped = new CopyOnWriteArrayList<>();
        Hooks.onErrorDropped(dropped::add);
        try {
            Gateway gateway = new Gateway(provider);
            ResilientRouter router = gateway.router(UpstreamTimeouts.DEFAULTS);
            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    JdkFlowAdapter.flowPublisherToFlux(router.stream(chat(true), gateway.observer)).blockLast();
                } catch (RuntimeException interrupted) {
                    // a blocked reader that is interrupted cancels the stream
                }
            });
            await("credentials are being fetched", () -> gateway.source.started.get() == 1);

            caller.interrupt();

            assertThat(caller.join(Duration.ofSeconds(2))).as("the caller stopped waiting").isTrue();
            await("the fetch is given up on", () -> gateway.source.givenUpOn.get() == 1);
            assertThat(gateway.outcomes).singleElement().asString().startsWith(PRIMARY).contains("cancelled");
            gateway.assertNothingIsHeldAgainstTheProvider();
            Thread.sleep(100);
            assertThat(dropped).as("failures left behind for Reactor to log").isEmpty();
        } finally {
            Hooks.resetOnErrorDropped();
        }
    }

    @ParameterizedTest
    @EnumSource
    void aCallerInterruptedWhileACallsCredentialsAreFetchedIsToldTheRequestWasCancelled(CloudProvider provider) throws InterruptedException {
        Gateway cutOnTime = new Gateway(provider);
        Gateway onAClockOfItsOwn = new Gateway(provider);

        assertInterruptedCallEndsAsCancelled(cutOnTime, cutOnTime.router(UpstreamTimeouts.DEFAULTS));
        assertInterruptedCallEndsAsCancelled(onAClockOfItsOwn, onAClockOfItsOwn.routerOnAClockOfItsOwn());
    }

    private static void assertInterruptedCallEndsAsCancelled(Gateway gateway, ResilientRouter router) throws InterruptedException {
        AtomicReference<Object> ended = new AtomicReference<>();
        Thread caller = Thread.ofVirtual().start(() -> {
            try {
                ended.set(router.complete(chat(false), gateway.observer));
            } catch (RuntimeException e) {
                ended.set(e);
            }
        });
        await("credentials are being fetched", () -> gateway.source.started.get() == 1);

        caller.interrupt();

        assertThat(caller.join(Duration.ofSeconds(2))).as("the caller stopped waiting").isTrue();
        assertThat(ended.get()).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("request_cancelled");
            assertThat(error.httpStatus()).isEqualTo(499);
        });
        assertThat(gateway.outcomes).singleElement().asString().startsWith(PRIMARY).contains("cancelled");
        gateway.assertNothingIsHeldAgainstTheProvider();
    }
}
