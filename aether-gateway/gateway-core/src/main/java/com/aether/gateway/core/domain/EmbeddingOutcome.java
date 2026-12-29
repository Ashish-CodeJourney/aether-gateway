package com.aether.gateway.core.domain;

import java.util.List;

/**
 * Result of an embeddings call, modelled like {@link ProviderResponse}:
 * failure is data, never an exception. Failures reuse
 * {@link ProviderResponse.ProviderError} so error codes, retryability and
 * failover attribution mean exactly what they mean on the chat path.
 */
public sealed interface EmbeddingOutcome permits EmbeddingOutcome.Success, EmbeddingOutcome.Failure {

    /** Error code for a provider with no embeddings API; the router treats it as "try the next chain member", not as a provider fault. */
    String EMBEDDINGS_NOT_SUPPORTED = "embeddings_not_supported";

    static Failure unsupportedBy(String providerName) {
        return new Failure(new ProviderResponse.ProviderError(
                EMBEDDINGS_NOT_SUPPORTED, "Provider " + providerName + " does not support embeddings", 400, false));
    }

    /**
     * The route fields are filled in by the router once it has walked the
     * chain; a result straight from a provider adapter (the one-argument
     * constructor) has no provider name, an empty chain and one attempt.
     *
     * @param servedByProvider the provider that answered
     * @param servedModel the model that provider was asked for
     * @param upstreamAttempts how many calls were made to providers for this request, on every
     *     provider tried: retries and failovers included
     * @param failoverChain the providers that were tried, in the order they were tried, ending with the one that answered
     */
    record Success(EmbeddingResponse response, String servedByProvider, String servedModel, int upstreamAttempts, List<String> failoverChain)
            implements EmbeddingOutcome {
        public Success {
            failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
        }

        public Success(EmbeddingResponse response) {
            this(response, null, null, 1, List.of());
        }

        /**
         * The same number as {@link #upstreamAttempts()}: for embeddings
         * it always counted every provider call.
         *
         * @deprecated use {@link #upstreamAttempts()}, the name shared with
         *     {@link ProviderResponse.Completion}.
         */
        @Deprecated
        public int attemptCount() {
            return upstreamAttempts;
        }
    }

    record Failure(ProviderResponse.ProviderError error) implements EmbeddingOutcome {
        public boolean isUnsupported() {
            return EMBEDDINGS_NOT_SUPPORTED.equals(error.errorCode());
        }
    }
}
