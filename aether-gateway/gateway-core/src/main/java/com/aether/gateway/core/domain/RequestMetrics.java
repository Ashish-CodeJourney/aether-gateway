package com.aether.gateway.core.domain;

/**
 * The tag set and measurements recorded for one completed
 * request. {@code apiKeyId} is deliberately the raw id string (not
 * cardinality-limited further), a known scale concern: the number of
 * metric series can grow with the number of API keys.
 */
public record RequestMetrics(
        String provider,
        String model,
        String routeAlias,
        String apiKeyId,
        String cacheOutcome,
        String status,
        long totalMs,
        long inputTokens,
        long outputTokens,
        double costUsd,
        double savedUsd,
        long cacheWriteTokens,
        long cacheReadTokens,
        double providerCacheSavedUsd) {

    public RequestMetrics(
            String provider, String model, String routeAlias, String apiKeyId, String cacheOutcome, String status,
            long totalMs, long inputTokens, long outputTokens, double costUsd, double savedUsd) {
        this(provider, model, routeAlias, apiKeyId, cacheOutcome, status, totalMs, inputTokens, outputTokens, costUsd, savedUsd, 0, 0, 0);
    }
}
