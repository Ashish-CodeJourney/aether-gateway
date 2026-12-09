package com.aether.gateway.core.domain.batch;

/**
 * Issue #26: a provider's view of one batch, in the provider's own ids and
 * OpenAI's status names. {@code outputFileId} and {@code errorFileId} are
 * whatever the provider's {@code results} call needs to read them back.
 */
public record ProviderBatch(String id, String status, String outputFileId, BatchCounts counts, String errorFileId) {

    public ProviderBatch {
        counts = counts == null ? BatchCounts.NONE : counts;
    }

    public ProviderBatch(String id, String status, String outputFileId, BatchCounts counts) {
        this(id, status, outputFileId, counts, null);
    }
}
