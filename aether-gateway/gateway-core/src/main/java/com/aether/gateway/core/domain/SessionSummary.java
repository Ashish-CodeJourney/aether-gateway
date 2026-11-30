package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

public record SessionSummary(
        String sessionId,
        long turns,
        long inputTokens,
        long outputTokens,
        BigDecimal costUsd,
        Instant startedAt,
        Instant lastActivityAt) {

    public long totalTokens() {
        return inputTokens + outputTokens;
    }

    public long durationMs() {
        return Duration.between(startedAt, lastActivityAt).toMillis();
    }
}
