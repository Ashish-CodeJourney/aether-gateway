package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.RetryBackoff;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.time.Duration;
import java.util.function.Function;

/**
 * How the router treats a provider that fails or is slow, for every
 * provider: the values of the {@link ResilienceSetting} properties, read
 * the same way by the gateway and by the Spring Boot starter. A property
 * that is not set, or is blank, keeps its default; one that cannot be
 * used is an error naming it, so the application does not start on it.
 *
 * @param retriesPerProvider how often one provider is asked again after a failure that can be retried
 * @param backoffBase doubled for each retry to give the longest it may wait; the wait is random up to that
 * @param backoffMax the longest wait before any retry
 * @param breakerWindow how many of the latest calls to a provider's model the failure rate is taken over
 * @param breakerMinimumCalls how many of those there must be before the breaker can open
 * @param breakerFailureRate the percentage of failed calls at which the breaker opens
 * @param breakerOpenTime how long an open breaker keeps calls away before it lets some through again
 * @param breakerHalfOpenCalls how many calls it then lets through to decide whether to close
 * @param maxConcurrentCalls how many calls one provider may have in flight; a call beyond that goes to the next provider
 * @param maxRetryAfterWait the longest wait a provider may ask for ({@code Retry-After}) and have it honoured; zero turns waiting off
 */
public record ResilienceSettings(int retriesPerProvider, Duration backoffBase, Duration backoffMax,
                                 int breakerWindow, int breakerMinimumCalls, int breakerFailureRate, Duration breakerOpenTime,
                                 int breakerHalfOpenCalls, int maxConcurrentCalls, Duration maxRetryAfterWait) {

    public static final ResilienceSettings DEFAULTS = of(setting -> null);

    public ResilienceSettings {
        ResilienceSetting.RETRIES_PER_PROVIDER.requireValid(retriesPerProvider);
        ResilienceSetting.BACKOFF_BASE.requireValid(backoffBase);
        ResilienceSetting.BACKOFF_MAX.requireValid(backoffMax);
        ResilienceSetting.BREAKER_WINDOW.requireValid(breakerWindow);
        ResilienceSetting.BREAKER_MINIMUM_CALLS.requireValid(breakerMinimumCalls);
        ResilienceSetting.BREAKER_FAILURE_RATE.requireValid(breakerFailureRate);
        ResilienceSetting.BREAKER_OPEN_TIME.requireValid(breakerOpenTime);
        ResilienceSetting.BREAKER_HALF_OPEN_CALLS.requireValid(breakerHalfOpenCalls);
        ResilienceSetting.MAX_CONCURRENT_CALLS.requireValid(maxConcurrentCalls);
        ResilienceSetting.RETRY_AFTER_MAX_WAIT.requireValid(maxRetryAfterWait);
        if (backoffBase.compareTo(backoffMax) > 0) {
            throw largerThan(ResilienceSetting.BACKOFF_BASE, ResilienceSetting.readable(backoffBase),
                    ResilienceSetting.BACKOFF_MAX, ResilienceSetting.readable(backoffMax));
        }
        if (breakerMinimumCalls > breakerWindow) {
            throw largerThan(ResilienceSetting.BREAKER_MINIMUM_CALLS, breakerMinimumCalls, ResilienceSetting.BREAKER_WINDOW, breakerWindow);
        }
    }

    /** Settings with the default for the longest wait a provider may ask for. */
    public ResilienceSettings(int retriesPerProvider, Duration backoffBase, Duration backoffMax,
                              int breakerWindow, int breakerMinimumCalls, int breakerFailureRate, Duration breakerOpenTime,
                              int breakerHalfOpenCalls, int maxConcurrentCalls) {
        this(retriesPerProvider, backoffBase, backoffMax, breakerWindow, breakerMinimumCalls, breakerFailureRate, breakerOpenTime,
                breakerHalfOpenCalls, maxConcurrentCalls, DEFAULTS.maxRetryAfterWait());
    }

    /** The settings in force, from each property's value as it is written; null or blank where it is not set. */
    public static ResilienceSettings of(Function<ResilienceSetting, String> written) {
        return new ResilienceSettings(
                number(ResilienceSetting.RETRIES_PER_PROVIDER, written),
                duration(ResilienceSetting.BACKOFF_BASE, written),
                duration(ResilienceSetting.BACKOFF_MAX, written),
                number(ResilienceSetting.BREAKER_WINDOW, written),
                number(ResilienceSetting.BREAKER_MINIMUM_CALLS, written),
                number(ResilienceSetting.BREAKER_FAILURE_RATE, written),
                duration(ResilienceSetting.BREAKER_OPEN_TIME, written),
                number(ResilienceSetting.BREAKER_HALF_OPEN_CALLS, written),
                number(ResilienceSetting.MAX_CONCURRENT_CALLS, written),
                duration(ResilienceSetting.RETRY_AFTER_MAX_WAIT, written));
    }

    /** A new registry whose breakers behave this way. */
    public CircuitBreakerRegistry circuitBreakers() {
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(breakerWindow)
                .minimumNumberOfCalls(breakerMinimumCalls)
                .failureRateThreshold(breakerFailureRate)
                .waitDurationInOpenState(breakerOpenTime)
                .permittedNumberOfCallsInHalfOpenState(breakerHalfOpenCalls)
                .build());
    }

    /** A new registry whose bulkheads have this size. */
    public BulkheadRegistry bulkheads() {
        return BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(maxConcurrentCalls).build());
    }

    public RetryBackoff backoff() {
        return new RetryBackoff(backoffBase.toMillis(), backoffMax.toMillis());
    }

    private static int number(ResilienceSetting setting, Function<ResilienceSetting, String> written) {
        return setting.number(written.apply(setting));
    }

    private static Duration duration(ResilienceSetting setting, Function<ResilienceSetting, String> written) {
        return setting.duration(written.apply(setting));
    }

    private static RoutingConfigurationException largerThan(ResilienceSetting larger, Object value, ResilienceSetting limit, Object most) {
        return new RoutingConfigurationException(larger.property() + " (" + value + ") must not be larger than "
                + limit.property() + " (" + most + ")");
    }
}
