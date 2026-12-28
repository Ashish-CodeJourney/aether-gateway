package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an answer says about where it came from, without an observer: the
 * provider, the model that provider was called with and the tokens used.
 * And what an observer cannot do: fail the request it watches.
 */
class AnswerAttributionTest {

    private static final Usage USED = Usage.of(10, 20);

    /** Reports a dated snapshot as its model, as vendors do. */
    private record Provider(String name, boolean down) implements ProviderAdapter {

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return down
                    ? new ProviderResponse.ProviderError("provider_error", "down", 503, true)
                    : new Completion(new ChatCompletionResponse("id", "chat.completion", 1L, request.model() + "-2026-01-01",
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), USED));
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(down
                    ? Flux.error(new ProviderStreamException(503, "provider_error", "down", true))
                    : Flux.just(new StreamChunk("s", 0, "hi", false), new StreamChunk("s", 1, "", true, List.of(), "stop", USED)));
        }
    }

    private static final RouteConfig ROUTE = new RouteConfig("smart",
            List.of(new ChainMember("primary", "small-model", null), new ChainMember("fallback", "large-model", null)));

    private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
    private final BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());

    private ResilientRouter routerWhere(boolean primaryIsDown) {
        Map<String, ProviderAdapter> adapters = Map.of("primary", new Provider("primary", primaryIsDown), "fallback", new Provider("fallback", false));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(ROUTE).filter(route -> route.alias().equals(alias));
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of(ROUTE.alias(), ROUTE);
            }
        };
        return new ResilientRouter(routing, breakers, bulkheads, new RetryBackoff(0, 0), 1, Duration.ofSeconds(5), null);
    }

    private static ChatCompletionRequest request() {
        return new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), false);
    }

    private static StreamAttribution readToTheEnd(Flow.Publisher<StreamChunk> stream) {
        JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(5));
        return AttributedStream.attributionOf(stream).orElseThrow();
    }

    @Test
    void aCompletionNamesTheModelTheServingProviderWasCalledWith() {
        Completion served = (Completion) routerWhere(false).complete(request());
        Completion failedOver = (Completion) routerWhere(true).complete(request());

        assertThat(served.servedModel()).isEqualTo("small-model");
        assertThat(served.cacheHit()).isFalse();
        assertThat(failedOver.servedByProvider()).isEqualTo("fallback");
        assertThat(failedOver.servedModel()).isEqualTo("large-model");
    }

    @Test
    void aStreamNamesTheModelToo() {
        StreamAttribution failedOver = readToTheEnd(routerWhere(true).stream(request()));

        assertThat(failedOver.servedByProvider()).isEqualTo("fallback");
        assertThat(failedOver.servedModel()).isEqualTo("large-model");
        assertThat(failedOver.cacheHit()).isFalse();
    }

    @Test
    void theUsageOfAStreamIsKnownByTheTimeTheChunkThatCarriesItArrives() {
        Flow.Publisher<StreamChunk> stream = routerWhere(false).stream(request());
        List<Optional<Usage>> seen = new CopyOnWriteArrayList<>();

        JdkFlowAdapter.flowPublisherToFlux(stream)
                .doOnNext(chunk -> seen.add(AttributedStream.attributionOf(stream).orElseThrow().usage()))
                .blockLast(Duration.ofSeconds(5));

        assertThat(seen).containsExactly(Optional.empty(), Optional.of(USED));
    }

    @Test
    void aStreamThatIsNotFromTheRouterHasNoAttribution() {
        assertThat(AttributedStream.attributionOf(new Provider("p", false).invokeStreaming(request()))).isEmpty();
    }

    private enum Fault implements ProviderAttemptObserver {
        THROWS_WHEN_AN_ATTEMPT_STARTS {
            @Override
            public InFlightAttempt started(ProviderAttempt attempt) {
                throw new IllegalStateException("observer broke");
            }
        },
        RETURNS_NOTHING {
            @Override
            public InFlightAttempt started(ProviderAttempt attempt) {
                return null;
            }
        },
        THROWS_WHEN_AN_ATTEMPT_ENDS {
            @Override
            public InFlightAttempt started(ProviderAttempt attempt) {
                return outcome -> {
                    throw new IllegalStateException("observer broke");
                };
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Fault.class)
    void anObserverThatFailsDoesNotFailTheCompletionItWatches(Fault observer) {
        ProviderResponse response = routerWhere(true).complete(request(), observer);

        assertThat(response).isInstanceOfSatisfying(Completion.class,
                completion -> assertThat(completion.servedByProvider()).isEqualTo("fallback"));
        assertNothingIsStillHeld();
    }

    @ParameterizedTest
    @EnumSource(Fault.class)
    void anObserverThatFailsDoesNotFailTheStreamItWatches(Fault observer) {
        StreamAttribution served = readToTheEnd(routerWhere(true).stream(request(), observer));

        assertThat(served.servedByProvider()).isEqualTo("fallback");
        assertThat(served.usage()).contains(USED);
        assertNothingIsStillHeld();
    }

    @Test
    void anObserverIsToldEveryAttemptInOrderWithTheModelItWasMadeWith() {
        List<String> told = new CopyOnWriteArrayList<>();
        ProviderAttemptObserver observer = attempt -> outcome -> told.add(
                attempt.number() + " " + attempt.provider() + "/" + attempt.model() + " " + outcome.outcome());

        routerWhere(true).complete(request(), observer);

        assertThat(told).containsExactly("1 primary/small-model failed_over", "2 primary/small-model failed_over", "3 fallback/large-model served");
        assertThat(AttemptOutcome.served().outcome()).isEqualTo("served");
    }

    private void assertNothingIsStillHeld() {
        assertThat(bulkheads.getAllBulkheads()).allSatisfy(
                bulkhead -> assertThat(bulkhead.getMetrics().getAvailableConcurrentCalls()).isEqualTo(1));
        assertThat(breakers.getAllCircuitBreakers()).extracting(CircuitBreaker::getState).containsOnly(CircuitBreaker.State.CLOSED);
    }
}
