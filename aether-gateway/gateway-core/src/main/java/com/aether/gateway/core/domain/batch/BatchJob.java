package com.aether.gateway.core.domain.batch;

import java.time.Instant;

/**
 * Issue #26: one batch, pinned to a single provider for its whole life.
 * {@code status} uses OpenAI's batch status names (validating,
 * in_progress, finalizing, completed, failed, expired, cancelling,
 * cancelled), whichever provider runs it. {@code outputFileId} is the
 * gateway's id of the results file, null until the batch has one.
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
        Instant createdAt) {

    public BatchJob {
        counts = counts == null ? BatchCounts.NONE : counts;
    }

    public BatchJob withProgress(String newStatus, BatchCounts newCounts, String newOutputFileId) {
        return new BatchJob(id, apiKeyId, provider, providerBatchId, routeAlias, model, endpoint, inputFileId,
                newOutputFileId, newStatus, newCounts, createdAt);
    }
}
