package com.aether.gateway.router.resilience;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import java.time.Duration;

/**
 * What stands between a request and a provider. Asked before a wait, so
 * that no request waits for a provider it would then not be let through
 * to. It only looks: whether a call is made is decided by the circuit
 * breaker and the bulkhead themselves when it is tried.
 */
record Door(CircuitBreaker breaker, Bulkhead bulkhead) {

    boolean isOpenAfter(Duration wait) {
        return wait.isZero() || circuitLetsACallThroughAfter(wait) && bulkhead.getMetrics().getAvailableConcurrentCalls() > 0;
    }

    /** An open circuit lets a trial call through once its open time has passed, counted from now at the latest. */
    private boolean circuitLetsACallThroughAfter(Duration wait) {
        return switch (breaker.getState()) {
            case FORCED_OPEN -> false;
            case OPEN -> wait.toMillis() >= breaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1);
            default -> true;
        };
    }
}
