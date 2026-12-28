package com.aether.gateway.core.domain;

import java.util.Optional;

/**
 * How one attempt at a provider ended.
 *
 * @param outcome {@code served}: this attempt's answer went to the caller. {@code failed_over}: it
 *     failed and another attempt followed, on the same provider or the next. {@code failed}: it
 *     failed and the call ended with it
 * @param errorType what went wrong, such as {@code provider_timeout} or {@code circuit_open}; empty
 *     for an attempt that served
 */
public record AttemptOutcome(String outcome, Optional<String> errorType) {

    public static AttemptOutcome served() {
        return new AttemptOutcome("served", Optional.empty());
    }

    public static AttemptOutcome failedOver(String errorType) {
        return new AttemptOutcome("failed_over", Optional.of(errorType));
    }

    public static AttemptOutcome failed(String errorType) {
        return new AttemptOutcome("failed", Optional.of(errorType));
    }
}
