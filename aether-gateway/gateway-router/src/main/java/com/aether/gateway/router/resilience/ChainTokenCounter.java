package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderTokenCount;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.RouteResolver;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.TokenCountUseCase;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;

/**
 * Asks the route's chain members, in attempt order, for a provider-side
 * input-token count and returns the first one that answers. A member
 * whose breaker is open is skipped. Counting is advisory, so it neither
 * retries nor records outcomes against the shared breakers: a failed
 * count must not make chat traffic fail over.
 */
public class ChainTokenCounter implements TokenCountUseCase {

    private final RoutingSource routingSource;
    private final CircuitBreakerRegistry breakerRegistry;
    private final RouteResolver routeResolver = new RouteResolver();
    private final Random random = new Random();

    public ChainTokenCounter(RoutingSource routingSource, CircuitBreakerRegistry breakerRegistry) {
        this.routingSource = routingSource;
        this.breakerRegistry = breakerRegistry;
    }

    @Override
    public Optional<ProviderTokenCount> countInputTokens(ChatCompletionRequest request) {
        Optional<RouteConfig> route = routingSource.routeFor(request.model());
        if (route.isEmpty()) {
            return Optional.empty();
        }
        return routeResolver.resolveAttemptOrder(route.get(), random).stream()
                .filter(this::isHealthy)
                .flatMap(member -> count(member, request).stream())
                .findFirst();
    }

    private boolean isHealthy(ChainMember member) {
        return breakerRegistry.circuitBreaker(member.provider() + ":" + member.model()).getState() != CircuitBreaker.State.OPEN;
    }

    private Optional<ProviderTokenCount> count(ChainMember member, ChatCompletionRequest request) {
        Optional<ProviderAdapter> adapter = routingSource.adapterFor(member.provider());
        if (adapter.isEmpty()) {
            return Optional.empty();
        }
        OptionalInt tokens = adapter.get().countInputTokens(request.withModel(member.model()));
        return tokens.isPresent() ? Optional.of(new ProviderTokenCount(tokens.getAsInt(), member.provider())) : Optional.empty();
    }
}
