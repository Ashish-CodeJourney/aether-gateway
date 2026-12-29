package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.router.routing.ResilienceSettings;

import java.time.Duration;
import java.util.Objects;

/**
 * When a provider that failed is asked again before the request moves on
 * to the next one.
 *
 * @param backoff the wait before the next try when the provider did not say how long to wait
 * @param maxRetriesPerProvider how often one provider is asked again within one request
 * @param maxRetryAfterWait the longest wait a provider may ask for ({@code Retry-After}) and have
 *     it honoured. The wait is made only when no other provider can be called, and a provider that
 *     asks for more is not asked again by the same request. It is also the longest that other
 *     requests try the provider last after it asked for a wait. Zero turns both off: no request waits, and no provider is left alone
 */
public record RetryRules(RetryBackoff backoff, int maxRetriesPerProvider, Duration maxRetryAfterWait) {

    /** The longest wait honoured when nothing else is configured. */
    public static final Duration DEFAULT_MAX_RETRY_AFTER_WAIT = ResilienceSettings.DEFAULTS.maxRetryAfterWait();

    public RetryRules {
        Objects.requireNonNull(backoff, "backoff");
        if (maxRetryAfterWait == null || maxRetryAfterWait.isNegative()) {
            throw new IllegalArgumentException("the longest Retry-After wait must be zero or longer, but is " + maxRetryAfterWait);
        }
    }

    /** These rules with waits of up to {@link #DEFAULT_MAX_RETRY_AFTER_WAIT} honoured. */
    public RetryRules(RetryBackoff backoff, int maxRetriesPerProvider) {
        this(backoff, maxRetriesPerProvider, DEFAULT_MAX_RETRY_AFTER_WAIT);
    }
}
