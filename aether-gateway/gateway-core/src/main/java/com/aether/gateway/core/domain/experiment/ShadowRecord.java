package com.aether.gateway.core.domain.experiment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Issue #29: one mirrored request. The candidate route's status, latency, tokens, cost and output, beside the
 * primary's latency and output, and the judge's 1-10 score and cost when the route names a judge. {@code apiKeyId}
 * is the caller whose request was mirrored (null when anonymous); the shadow call is never charged to that key.
 */
public record ShadowRecord(UUID id, String route, String candidateRoute, String apiKeyId, String status, String errorCode,
                           int primaryLatencyMs, int latencyMs, int inputTokens, int outputTokens, BigDecimal costUsd,
                           String primaryOutput, String output, Integer judgeScore, BigDecimal judgeCostUsd, Instant createdAt) {

    public BigDecimal totalCostUsd() {
        return costUsd.add(judgeCostUsd);
    }
}
