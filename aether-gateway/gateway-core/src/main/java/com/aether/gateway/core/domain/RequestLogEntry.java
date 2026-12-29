package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One row of the structured request log, matching db/migrations' request_log table exactly.
 *
 * @param attemptCount calls made to providers for the request, retries and failovers included,
 *     zero when none was made (a cache hit, a refusal). The row of an MCP
 *     tool call says 1, whether or not the call was allowed. Rows written up
 *     to 1.6.0 hold the older per-endpoint number
 */
public record RequestLogEntry(
        UUID id,
        UUID apiKeyId,
        String traceId,
        String routeAlias,
        String provider,
        String model,
        UUID promptId,
        Integer promptVersion,
        boolean streamed,
        String cacheOutcome,
        Double similarity,
        Integer inputTokens,
        Integer outputTokens,
        BigDecimal costUsd,
        BigDecimal savedUsd,
        Integer ttfbMs,
        Integer totalMs,
        Integer attemptCount,
        List<String> failoverChain,
        String status,
        String errorCode,
        Instant createdAt,
        String sessionId,
        List<String> toolCalls,
        String tier,
        String tierClassified,
        String abArm,
        String customerId,
        String featureId,
        BigDecimal tierSavingsUsd,
        List<String> toolResultFlags,
        UUID linkedRequestId) {
    public RequestLogEntry {
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        toolResultFlags = toolResultFlags == null ? List.of() : List.copyOf(toolResultFlags);
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls,
            String tier, String tierClassified, String abArm, String customerId, String featureId) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, null, List.of());
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls,
            String tier, String tierClassified, String abArm, String customerId, String featureId, BigDecimal tierSavingsUsd) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, tierSavingsUsd, List.of());
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls,
            String tier, String tierClassified, String abArm) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, null, null);
    }

    /** The end customer and product feature the caller attributed this request to (both optional). */
    public RequestLogEntry withAttribution(String customer, String feature) {
        return new RequestLogEntry(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome,
                similarity, inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customer, feature, tierSavingsUsd,
                toolResultFlags, linkedRequestId);
    }

    /** What a tiered request saved against always using the strong tier; null for any other request. */
    public RequestLogEntry withTierSavings(BigDecimal saved) {
        return new RequestLogEntry(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome,
                similarity, inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, saved, toolResultFlags, linkedRequestId);
    }

    /** The prompt-injection rules this request's tool results matched (rule names only, never content). */
    public RequestLogEntry withToolResultFlags(List<String> rules) {
        return new RequestLogEntry(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome,
                similarity, inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, tierSavingsUsd, rules, linkedRequestId);
    }

    /** The request this entry's call was made for (a cache judge's call names the request it judged); null otherwise. */
    public RequestLogEntry withLinkedRequest(UUID linked) {
        return new RequestLogEntry(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome,
                similarity, inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, tierSavingsUsd,
                toolResultFlags, linked);
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls,
            String tier, String tierClassified, String abArm, String customerId, String featureId, BigDecimal tierSavingsUsd,
            List<String> toolResultFlags) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, abArm, customerId, featureId, tierSavingsUsd,
                toolResultFlags, null);
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls,
            String tier, String tierClassified) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, tier, tierClassified, null);
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt, String sessionId, List<String> toolCalls) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, sessionId, toolCalls, null, null);
    }

    public RequestLogEntry(
            UUID id, UUID apiKeyId, String traceId, String routeAlias, String provider, String model,
            UUID promptId, Integer promptVersion, boolean streamed, String cacheOutcome, Double similarity,
            Integer inputTokens, Integer outputTokens, BigDecimal costUsd, BigDecimal savedUsd,
            Integer ttfbMs, Integer totalMs, Integer attemptCount, List<String> failoverChain,
            String status, String errorCode, Instant createdAt) {
        this(id, apiKeyId, traceId, routeAlias, provider, model, promptId, promptVersion, streamed, cacheOutcome, similarity,
                inputTokens, outputTokens, costUsd, savedUsd, ttfbMs, totalMs, attemptCount, failoverChain,
                status, errorCode, createdAt, null, List.of());
    }
}
