package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** A router can be told to forget what earlier calls taught it, so that the next call starts with every provider in its place. */
class ForgetFailuresTest {

    private final List<String> asked = new ArrayList<>();
    private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
            .slidingWindowSize(2).minimumNumberOfCalls(2).waitDurationInOpenState(Duration.ofHours(1)).build());
    private final BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(1).build());

    private ProviderAdapter failing(String name, UpstreamFailure failure) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                asked.add(name);
                return failure.asProviderError();
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public EmbeddingOutcome embed(EmbeddingRequest request) {
                asked.add(name);
                return failure.asEmbeddingFailure();
            }
        };
    }

    /** "limited" asks for an hour, "down" just fails. */
    private final RoutingSource routing = new RoutingSource() {
        private final Map<String, ProviderAdapter> providers = Map.of(
                "limited", failing("limited", UpstreamFailure.httpStatus(429, "busy").withRetryAfter(Optional.of(Duration.ofHours(1)))),
                "down", failing("down", UpstreamFailure.httpStatus(503, "down")));

        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return Optional.of(new RouteConfig(alias, List.of(new ChainMember("limited", "m", null), new ChainMember("down", "m", null))));
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            return Optional.ofNullable(providers.get(providerName));
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return Map.of();
        }
    };

    private static final class StillTime implements SimulatedTime {
        @Override
        public long getAsLong() {
            return 0;
        }

        @Override
        public void pass(Duration duration) {
        }
    }

    private final RetryRules rules = new RetryRules(new RetryBackoff(0, 0), 0, Duration.ofSeconds(10));
    private final ResilientRouter chat = new ResilientRouter(routing, breakers, bulkheads, rules, Duration.ofMinutes(1), null, new StillTime());
    private final ResilientEmbeddingRouter embeddings =
            new ResilientEmbeddingRouter(routing, breakers, bulkheads, rules, Duration.ofMinutes(1), null, new StillTime());

    private List<String> askedByChat() {
        asked.clear();
        chat.complete(new ChatCompletionRequest("any", List.of(new ChatMessage("user", "hi")), false));
        return List.copyOf(asked);
    }

    private List<String> askedByEmbedding() {
        asked.clear();
        embeddings.embed(new EmbeddingRequest("any", List.of("hi"), null));
        return List.copyOf(asked);
    }

    @Test
    void aWaitAProviderAskedForIsForgotten() {
        assertThat(askedByChat()).containsExactly("limited", "down");
        assertThat(askedByChat()).startsWith("down");

        chat.forgetFailures();

        assertThat(askedByChat()).containsExactly("limited", "down");
    }

    @Test
    void openCircuitsAreClosedAndTheirCountStartsAgain() {
        askedByChat();
        askedByChat();
        assertThat(askedByChat()).doesNotContain("down");

        chat.forgetFailures();

        assertThat(askedByChat()).containsExactly("limited", "down");
        assertThat(breakers.circuitBreaker("down:m").getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void embeddingsForgetToo() {
        askedByEmbedding();
        askedByEmbedding();
        assertThat(askedByEmbedding()).isNotEqualTo(List.of("limited", "down"));

        embeddings.forgetFailures();

        assertThat(askedByEmbedding()).containsExactly("limited", "down");
    }

    @Test
    void oneProviderCanBeForgivenAlone() {
        askedByChat();
        askedByChat();

        chat.forgetFailures("limited");

        assertThat(askedByChat()).containsExactly("limited");
    }

    @Test
    void aCallInFlightKeepsItsPlace() {
        Bulkhead slots = bulkheads.bulkhead("down");
        assertThat(slots.tryAcquirePermission()).isTrue();

        chat.forgetFailures();

        assertThat(slots.getMetrics().getAvailableConcurrentCalls()).isZero();
    }
}
