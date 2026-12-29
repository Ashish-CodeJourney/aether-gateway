package com.aether.gateway.core.domain.audit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One request as the audit export describes it.
 *
 * @param attemptCount calls made to providers for the request, retries and failovers included, zero
 *     when none was made. The record of an MCP tool call says 1, whether or not the call was allowed
 */
public record AuditRecord(
        UUID id,
        Instant timestamp,
        UUID apiKeyId,
        String route,
        String provider,
        String model,
        boolean streamed,
        String cacheStatus,
        Integer inputTokens,
        Integer outputTokens,
        BigDecimal costUsd,
        BigDecimal savedUsd,
        Integer totalMs,
        Integer attemptCount,
        List<String> failoverChain,
        String status,
        String errorCode,
        String sessionId,
        String prompt,
        String response) {

    public AuditRecord {
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
    }
}
