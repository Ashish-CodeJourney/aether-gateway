package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.Optional;

/**
 * How one attempt at a provider ended.
 *
 * @param retryAfter how long the provider asked to be left alone when it failed, or how much of
 *     that time was left when it was passed over because of it; empty when the provider did not say
 */
public record AttemptOutcome(String outcome, Optional<String> errorType, Optional<Duration> retryAfter) {

    /**
     * The error type of an attempt at a provider that was not called,
     * because it had asked an earlier request to come back later and that
     * time had not passed.
     */
    public static final String WAITING_RETRY_AFTER = "waiting_retry_after";

    public AttemptOutcome(String outcome, Optional<String> errorType) {
        this(outcome, errorType, Optional.empty());
    }

    public static AttemptOutcome served() {
        return new AttemptOutcome("served", Optional.empty());
    }

    public static AttemptOutcome failedOver(String errorType) {
        return new AttemptOutcome("failed_over", Optional.of(errorType));
    }

    public static AttemptOutcome failed(String errorType) {
        return new AttemptOutcome("failed", Optional.of(errorType));
    }

    /** This outcome with the wait the provider asked for. */
    public AttemptOutcome withRetryAfter(Optional<Duration> hint) {
        return new AttemptOutcome(outcome, errorType, hint);
    }
}
