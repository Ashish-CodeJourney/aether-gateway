package com.aether.gateway.testkit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Closes the breakers an application keeps for the life of its context, for a test that must not name Resilience4j's types. */
class CircuitsTest {

    @Test
    void closesEveryBreakerAndForgetsItsFailures() {
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        CircuitBreaker open = registry.circuitBreaker("primary:gpt-5-mini");
        open.transitionToOpenState();
        CircuitBreaker forced = registry.circuitBreaker("fallback:claude-haiku-5-5");
        forced.transitionToForcedOpenState();
        CircuitBreaker failing = registry.circuitBreaker("spare:llama");
        failing.onError(1, java.util.concurrent.TimeUnit.MILLISECONDS, new IllegalStateException("down"));

        Circuits.closeAll(registry);

        assertThat(registry.getAllCircuitBreakers()).extracting(CircuitBreaker::getState).containsOnly(CircuitBreaker.State.CLOSED);
        assertThat(failing.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    void anythingElseIsRefusedWithWhatToPass() {
        assertThatThrownBy(() -> Circuits.closeAll("not a registry"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Circuits.closeAll needs the application's CircuitBreakerRegistry, got java.lang.String. "
                        + "In a Spring Boot test that is context.getBean(\"aetherCircuitBreakerRegistry\")");
        assertThatThrownBy(() -> Circuits.closeAll(null)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("got null");
    }

    @Test
    void itsSignatureNamesNoResilience4jTypeSoATestCompilesWithoutTheLibrary() {
        assertThat(Arrays.stream(Circuits.class.getDeclaredMethods())
                .filter(method -> java.lang.reflect.Modifier.isPublic(method.getModifiers()))
                .flatMap(method -> Arrays.stream(method.getParameterTypes())))
                .containsExactly(Object.class);
    }
}
