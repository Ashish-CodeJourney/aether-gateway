package com.aether.gateway.core.domain.batch;

import com.aether.gateway.core.domain.RequestAttribution;

import java.time.Instant;

/**
 * Issue #26: one batch, pinned to a single provider for its whole life.
 * {@code status} uses OpenAI's batch status names (validating,
 * in_progress, finalizing, completed, failed, expired, cancelling,
 * cancelled), whichever provider runs it. {@code outputFileId} is the
 * gateway's id of the results file, null until the batch has one.
 * {@code attribution} is the end customer and feature the batch was
 * created for (issue #109), carried onto its billed request log entry.
 * {@code errorFileId} is the gateway's id of the provider's error file,
 * and {@code reservedTokens} the estimate reserved against the key's
 * budget at creation, settled against real usage once the batch ends.
 */
public record BatchJob(
        String id,
        String apiKeyId,
        String provider,
        String providerBatchId,
        String routeAlias,
        String model,
        String endpoint,
        String inputFileId,
        String outputFileId,
        String status,
        BatchCounts counts,
        Instant createdAt,
        RequestAttribution attribution,
        String errorFileId,
        long reservedTokens) {

    public BatchJob(String id, String apiKeyId, String provider, String providerBatchId, String routeAlias, String model,
                    String endpoint, String inputFileId, String outputFileId, String status, BatchCounts counts, Instant createdAt,
                    RequestAttribution attribution) {
        this(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId, outputFileId, status, counts,
                createdAt, attribution, null, 0);
    }

    public BatchJob {
        counts = counts == null ? BatchCounts.NONE : counts;
        attribution = attribution == null ? RequestAttribution.NONE : attribution;
    }

    public BatchJob(String id, String apiKeyId, String provider, String providerBatchId, String routeAlias, String model,
                    String endpoint, String inputFileId, String outputFileId, String status, BatchCounts counts, Instant createdAt) {
        this(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId, outputFileId, status, counts, createdAt,
                RequestAttribution.NONE);
    }

    public BatchJob withProgress(String newStatus, BatchCounts newCounts, String newOutputFileId) {
        return withProgress(newStatus, newCounts, newOutputFileId, errorFileId);
    }

    public BatchJob withProgress(String newStatus, BatchCounts newCounts, String newOutputFileId, String newErrorFileId) {
        return new BatchJob(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId,
                newOutputFileId, newStatus, newCounts, createdAt, attribution, newErrorFileId, reservedTokens);
    }

    public BatchJob withAttribution(RequestAttribution newAttribution) {
        return new BatchJob(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId,
                outputFileId, status, counts, createdAt, newAttribution, errorFileId, reservedTokens);
    }

    public BatchJob withReservedTokens(long tokens) {
        return new BatchJob(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId,
                outputFileId, status, counts, createdAt, attribution, errorFileId, tokens);
    }

    /** OpenAI's terminal batch statuses: the batch will not change again. */
    public boolean isFinished() {
        return switch (status) {
            case "completed", "failed", "expired", "cancelled" -> true;
            default -> false;
        };
    }
}
