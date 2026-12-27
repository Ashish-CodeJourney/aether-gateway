package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The routers measure the request-wide timeout budget on an injectable
 * nanosecond clock, so a test can make a provider "take" seconds without
 * sleeping.
 */
class RouterClockTest {

    private static final Duration BUDGET = Duration.ofSeconds(5);
    private static final RouteConfig PRIMARY_THEN_FALLBACK = new RouteConfig("mock", List.of(
            new ChainMember("primary", "mock", null),
            new ChainMember("fallback", "mock", null)));

    private static final class SlowThenUnavailable implements ProviderAdapter {
        private final AtomicLong clockNanos;
        private final Duration takes;

        SlowThenUnavailable(AtomicLong clockNanos, Duration takes) {
            this.clockNanos = clockNanos;
            this.takes = takes;
        }

        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            clockNanos.addAndGet(takes.toNanos());
            return new ProviderResponse.ProviderError("provider_error", "down", 503, true);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
                clockNanos.addAndGet(takes.toNanos());
                return Flux.error(new ProviderStreamException(503, "provider_error", "down", true));
            }));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            clockNanos.addAndGet(takes.toNanos());
            return new EmbeddingOutcome.Failure(new ProviderResponse.ProviderError("provider_error", "down", 503, true));
        }
    }

    private static final class Healthy implements ProviderAdapter {
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String providerName() {
            return "fallback";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 0L, "mock",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true)));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return new EmbeddingOutcome.Success(new EmbeddingResponse("mock", List.of(new Embedding(0, List.of(0.1f))), 1));
        }
    }

    private static RoutingSource routing(ProviderAdapter primary, ProviderAdapter fallback) {
        Map<String, ProviderAdapter> adapters = Map.of("primary", primary, "fallback", fallback);
        return new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.of(PRIMARY_THEN_FALLBACK);
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of(PRIMARY_THEN_FALLBACK.alias(), PRIMARY_THEN_FALLBACK);
            }
        };
    }

    private static ResilientRouter chatRouter(AtomicLong clockNanos, ProviderAdapter primary, ProviderAdapter fallback) {
        return new ResilientRouter(routing(primary, fallback), CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(0, 0), 0, BUDGET, null, clockNanos::get);
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hi")), stream);
    }

    private static Throwable errorOf(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        Throwable[] error = new Throwable[1];
        JdkFlowAdapter.flowPublisherToFlux(stream)
                .onErrorResume(failure -> {
                    error[0] = failure;
                    return Flux.empty();
                })
                .blockLast(Duration.ofSeconds(5));
        return error[0];
    }

    @Test
    void aProviderThatUsesUpTheBudgetOnTheInjectedClockLeavesNoTimeToFailOver() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy fallback = new Healthy();
        ResilientRouter router = chatRouter(clockNanos, new SlowThenUnavailable(clockNanos, Duration.ofSeconds(6)), fallback);

        ProviderResponse result = router.complete(request(false));

        assertThat(result).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("no_healthy_provider"));
        assertThat(fallback.calls).hasValue(0);
    }

    @Test
    void aProviderThatFailsWithinTheBudgetOnTheInjectedClockStillFailsOver() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy fallback = new Healthy();
        ResilientRouter router = chatRouter(clockNanos, new SlowThenUnavailable(clockNanos, Duration.ofSeconds(1)), fallback);

        ProviderResponse result = router.complete(request(false));

        assertThat(result).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                completion -> assertThat(completion.servedByProvider()).isEqualTo("fallback"));
    }

    @Test
    void aStreamThatUsesUpTheBudgetBeforeItsFirstChunkLeavesNoTimeToFailOver() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy fallback = new Healthy();
        ResilientRouter router = chatRouter(clockNanos, new SlowThenUnavailable(clockNanos, Duration.ofSeconds(6)), fallback);

        Throwable error = errorOf(router.stream(request(true)));

        assertThat(error).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo("no_healthy_provider"));
        assertThat(fallback.calls).hasValue(0);
    }

    @Test
    void anEmbeddingProviderThatUsesUpTheBudgetOnTheInjectedClockLeavesNoTimeToFailOver() {
        AtomicLong clockNanos = new AtomicLong();
        Healthy fallback = new Healthy();
        ResilientEmbeddingRouter router = new ResilientEmbeddingRouter(
                routing(new SlowThenUnavailable(clockNanos, Duration.ofSeconds(6)), fallback),
                CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(0, 0), 0, BUDGET, null, clockNanos::get);

        EmbeddingOutcome outcome = router.embed(new EmbeddingRequest("mock", List.of("hello"), null));

        assertThat(outcome).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class,
                failure -> assertThat(failure.error().errorCode()).isEqualTo("no_healthy_provider"));
        assertThat(fallback.calls).hasValue(0);
    }
}
