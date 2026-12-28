package com.aether.gateway.testkit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * Circuit breakers an application keeps for as long as its context lives,
 * closed between tests so that failures scripted in one do not leave a
 * provider skipped in the next.
 *
 * <pre>{@code
 * Circuits.closeAll(context.getBean("aetherCircuitBreakerRegistry"));
 * }</pre>
 *
 * It takes the registry as an {@code Object}, so a test needs no
 * Resilience4j on its compile classpath. An {@link AetherTestGateway} has
 * breakers of its own and one per test; use
 * {@link AetherTestGateway#closeCircuit} there.
 */
public final class Circuits {

    private Circuits() {
    }

    /** Closes every breaker in this {@code CircuitBreakerRegistry} and forgets the failures it counted. */
    public static void closeAll(Object circuitBreakerRegistry) {
        if (!(circuitBreakerRegistry instanceof CircuitBreakerRegistry registry)) {
            throw new IllegalArgumentException("Circuits.closeAll needs the application's CircuitBreakerRegistry, got "
                    + (circuitBreakerRegistry == null ? "null" : circuitBreakerRegistry.getClass().getName())
                    + ". In a Spring Boot test that is context.getBean(\"aetherCircuitBreakerRegistry\")");
        }
        registry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }
}
