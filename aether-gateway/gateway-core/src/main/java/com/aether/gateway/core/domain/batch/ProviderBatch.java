package com.aether.gateway.core.domain.batch;

/** Issue #26: a provider's view of one batch, in the provider's own ids and OpenAI's status names. */
public record ProviderBatch(String id, String status, String outputFileId, BatchCounts counts) {

    public ProviderBatch {
        counts = counts == null ? BatchCounts.NONE : counts;
    }
}
