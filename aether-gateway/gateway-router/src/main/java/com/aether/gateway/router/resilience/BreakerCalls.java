package com.aether.gateway.router.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import java.util.function.Predicate;
import java.util.function.Supplier;

final class BreakerCalls {

    private BreakerCalls() {
    }

    /**
     * {@link CircuitBreaker#executeSupplier} with one difference (issue
     * #198): a result that {@code neverCalledUpstream} accepts hands the
     * permission back instead of being recorded. A provider the gateway
     * has no credentials for was not called, so the attempt says nothing
     * about its health: counted as a failure it would open the breaker
     * and hide the real cause behind {@code circuit_open}, counted as a
     * success it would close a half-open one.
     */
    static <T> T execute(CircuitBreaker breaker, Supplier<T> call, Predicate<T> neverCalledUpstream) {
        breaker.acquirePermission();
        long start = breaker.getCurrentTimestamp();
        T result;
        try {
            result = call.get();
        } catch (RuntimeException e) {
            breaker.onError(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), e);
            throw e;
        }
        if (neverCalledUpstream.test(result)) {
            breaker.releasePermission();
            return result;
        }
        breaker.onResult(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), result);
        return result;
    }
}
