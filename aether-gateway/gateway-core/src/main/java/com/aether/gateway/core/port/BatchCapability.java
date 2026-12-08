package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.ProviderBatch;

/**
 * Issue #26: a provider's asynchronous batch API, offered through
 * {@link ProviderAdapter#batches()} by the adapters whose provider has
 * one. Input is always OpenAI batch input JSONL with each line's model
 * already set to the provider's model; an adapter whose provider speaks
 * another format translates it, and translates results back to OpenAI's
 * output format. Every method throws
 * {@link com.aether.gateway.core.domain.batch.BatchProviderException} on failure.
 */
public interface BatchCapability {

    /** Uploads batch input and returns the provider's file id for it. */
    String uploadInput(byte[] jsonl);

    ProviderBatch create(String providerInputFileId, String endpoint, String completionWindow);

    ProviderBatch retrieve(String providerBatchId);

    ProviderBatch cancel(String providerBatchId);

    BatchResults results(String providerOutputFileId);
}
