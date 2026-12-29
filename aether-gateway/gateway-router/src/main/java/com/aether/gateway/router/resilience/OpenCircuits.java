package com.aether.gateway.router.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Since when the circuits of a registry have been open, which a circuit
 * breaker does not tell. Read from each breaker's own clock, because that
 * is the one it closes by.
 */
final class OpenCircuits {

    private final ConcurrentMap<String, Instant> openSince = new ConcurrentHashMap<>();

    OpenCircuits(CircuitBreakerRegistry breakers) {
        breakers.getEventPublisher()
                .onEntryAdded(added -> watch(added.getAddedEntry()))
                .onEntryReplaced(replaced -> watch(replaced.getNewEntry()));
        breakers.getAllCircuitBreakers().forEach(this::watch);
    }

    private void watch(CircuitBreaker breaker) {
        breaker.getEventPublisher().onStateTransition(change -> {
            if (change.getStateTransition().getToState() == CircuitBreaker.State.OPEN) {
                openSince.put(breaker.getName(), now(breaker));
            } else {
                openSince.remove(breaker.getName());
            }
        });
    }

    /**
     * How long an open circuit still turns calls away; it lets one
     * through only after that, not at that instant. The whole open time
     * when it is not known since when it has been open.
     */
    Duration timeLeft(CircuitBreaker breaker) {
        Instant now = now(breaker);
        Duration openTime = Duration.ofMillis(breaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1));
        return Duration.between(now, openSince.getOrDefault(breaker.getName(), now).plus(openTime));
    }

    private static Instant now(CircuitBreaker breaker) {
        return breaker.getCircuitBreakerConfig().getClock().instant();
    }
}
