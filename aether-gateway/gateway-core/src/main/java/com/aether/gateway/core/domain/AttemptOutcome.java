package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;

/**
 * How one attempt at a provider ended.
 *
 * @param outcome {@code served}: this attempt's answer went to the caller. {@code failed_over}: it
 *     failed and another attempt followed, on the same provider or the next. {@code failed}: it
 *     failed and the call ended with it
 * @param errorType what went wrong, such as {@code provider_timeout} or {@code circuit_open}; empty
 *     for an attempt that served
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

    /**
     * The error type of an attempt that ended when the provider, built
     * for this very request, turned out to ignore a parameter the request
     * does not allow to be ignored. It was not called.
     */
    public static final String WOULD_IGNORE_PARAMETER = "would_ignore_parameter";

    public AttemptOutcome(String outcome, Optional<String> errorType) {
        this(outcome, errorType, Optional.empty());
    }

    private static final Set<String> NOTHING_WAS_SENT = Set.of("circuit_open", "bulkhead_full", UpstreamFailure.CREDENTIALS_MISSING,
            WAITING_RETRY_AFTER, WOULD_IGNORE_PARAMETER, EmbeddingOutcome.EMBEDDINGS_NOT_SUPPORTED);

    private static final Set<String> NOT_TRIED = Set.of(WAITING_RETRY_AFTER, WOULD_IGNORE_PARAMETER);

    /**
     * Whether this attempt puts its provider in the answer's
     * {@code failoverChain}. A provider turned away by its circuit,
     * bulkhead or credentials is in it although it was not called; one left
     * out for a parameter it would ignore, or for a wait it had asked an
     * earlier request for, is not.
     */
    public boolean triedTheProvider() {
        return errorType.filter(NOT_TRIED::contains).isEmpty();
    }

    /**
     * Whether this attempt was a call to a provider, which is what
     * {@code upstreamAttempts} counts. It is false for a provider that was
     * passed over: an open circuit, a full bulkhead, no credentials, no
     * embeddings API, a parameter it would ignore, or a wait it had asked
     * an earlier request for.
     */
    public boolean reachedAProvider() {
        return errorType.filter(NOTHING_WAS_SENT::contains).isEmpty();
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
