package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.util.List;

/**
 * One model call as telemetry describes it.
 *
 * @param attemptCount calls made to providers for the request, retries and failovers included, zero
 *     when none was made
 */
public record GenAiOperation(
        String operationName,
        String providerName,
        String requestModel,
        String responseModel,
        long inputTokens,
        long outputTokens,
        List<String> finishReasons,
        Double temperature,
        Integer maxTokens,
        BigDecimal costUsd,
        String cacheStatus,
        int attemptCount,
        List<String> failoverChain,
        String status,
        long durationMs,
        String inputContent,
        String outputContent) {

    public GenAiOperation {
        finishReasons = finishReasons == null ? List.of() : List.copyOf(finishReasons);
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
        costUsd = costUsd == null ? BigDecimal.ZERO : costUsd;
    }

    public boolean succeeded() {
        return "OK".equals(status);
    }
}
