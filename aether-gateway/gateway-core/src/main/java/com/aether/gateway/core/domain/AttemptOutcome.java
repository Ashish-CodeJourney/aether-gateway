package com.aether.gateway.core.domain;

import java.util.Optional;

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
