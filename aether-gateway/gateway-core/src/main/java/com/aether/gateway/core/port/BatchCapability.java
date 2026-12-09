package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;

/**
 * Issue #26: a provider's asynchronous batch API, offered through
 * {@link ProviderAdapter#batches()} by the adapters whose provider has
 * one. A provider that speaks OpenAI's batch format stores the input
 * itself ({@link #storesInput()}) and returns OpenAI output JSONL. Any
 * other provider gets the batch's lines as domain requests when the batch
 * is created, translates them to its own format, and returns one
 * {@link com.aether.gateway.core.domain.batch.BatchOutcome} per line.
 * Every method throws
 * {@link com.aether.gateway.core.domain.batch.BatchProviderException} on failure.
 */
public interface BatchCapability {

    /**
     * True when the provider keeps batch input in a file API of its own
     * (OpenAI's {@code /files}). Otherwise the gateway keeps the input and
     * hands the batch's lines to {@link #create} as domain requests.
     */
    default boolean storesInput() {
        return true;
    }

    /** Uploads batch input and returns the provider's file id for it; only called when {@link #storesInput()}. */
    default String uploadInput(byte[] jsonl) {
        throw new UnsupportedOperationException("This provider takes batch input when the batch is created");
    }

    ProviderBatch create(BatchSubmission submission, String endpoint, String completionWindow);

    ProviderBatch retrieve(String providerBatchId);

    ProviderBatch cancel(String providerBatchId);

    /** Reads a batch's results back, given the output (or error) file id its {@link ProviderBatch} reported. */
    BatchResults results(String providerOutputFileId);
}
