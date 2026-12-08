package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderTokenCount;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

class ChainTokenCounterTest {

    private static final RouteConfig ROUTE = new RouteConfig("chat", List.of(
            new ChainMember("primary", "upstream-a", null),
            new ChainMember("fallback", "upstream-b", null)));

    private static ChatCompletionRequest request() {
        return new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false);
    }

    private record CountingAdapter(String providerName, OptionalInt count, List<String> modelsAsked) implements ProviderAdapter {
        CountingAdapter(String providerName, OptionalInt count) {
            this(providerName, count, new ArrayList<>());
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OptionalInt countInputTokens(ChatCompletionRequest request) {
            modelsAsked.add(request.model());
            return count;
        }
    }

    private record NonCountingAdapter(String providerName) implements ProviderAdapter {
        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private static ChainTokenCounter counter(Map<String, ProviderAdapter> adapters, CircuitBreakerRegistry breakers) {
        RoutingSource source = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return alias.equals(ROUTE.alias()) ? Optional.of(ROUTE) : Optional.empty();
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
        return new ChainTokenCounter(source, breakers);
    }

    @Test
    void returnsTheFirstChainMembersCountAskedForItsUpstreamModel() {
        var primary = new CountingAdapter("primary", OptionalInt.of(42));
        var fallback = new CountingAdapter("fallback", OptionalInt.of(7));

        var count = counter(Map.of("primary", primary, "fallback", fallback), CircuitBreakerRegistry.ofDefaults()).countInputTokens(request());

        assertThat(count).contains(new ProviderTokenCount(42, "primary"));
        assertThat(primary.modelsAsked()).containsExactly("upstream-a");
        assertThat(fallback.modelsAsked()).isEmpty();
    }

    @Test
    void movesPastAMemberThatCannotCountOrWhoseCountFailed() {
        var failing = new CountingAdapter("primary", OptionalInt.empty());
        var fallback = new CountingAdapter("fallback", OptionalInt.of(7));

        var count = counter(Map.of("primary", failing, "fallback", fallback), CircuitBreakerRegistry.ofDefaults())
                .countInputTokens(request());

        assertThat(count).contains(new ProviderTokenCount(7, "fallback"));
    }

    @Test
    void skipsAMemberWhoseBreakerIsOpen() {
        var primary = new CountingAdapter("primary", OptionalInt.of(42));
        var fallback = new CountingAdapter("fallback", OptionalInt.of(7));
        var breakers = CircuitBreakerRegistry.ofDefaults();
        breakers.circuitBreaker("primary:upstream-a").transitionToOpenState();

        var count = counter(Map.of("primary", primary, "fallback", fallback), breakers).countInputTokens(request());

        assertThat(count).contains(new ProviderTokenCount(7, "fallback"));
        assertThat(primary.modelsAsked()).isEmpty();
    }

    @Test
    void isEmptyWhenNoMemberCanCount() {
        var count = counter(Map.of("primary", new NonCountingAdapter("primary"), "fallback", new NonCountingAdapter("fallback")),
                CircuitBreakerRegistry.ofDefaults()).countInputTokens(request());

        assertThat(count).isEmpty();
    }

    @Test
    void isEmptyForAnUnknownRoute() {
        var count = counter(Map.of(), CircuitBreakerRegistry.ofDefaults())
                .countInputTokens(new ChatCompletionRequest("nope", List.of(new ChatMessage("user", "hi")), false));

        assertThat(count).isEmpty();
    }
}
