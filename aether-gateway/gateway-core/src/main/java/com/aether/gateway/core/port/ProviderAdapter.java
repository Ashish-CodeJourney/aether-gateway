package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.Flow;

/**
 * Normalises a request, invokes a specific named provider, and
 * normalises the response/stream back to domain types. One instance
 * exists per configured provider; the built-in ones are
 * implemented in gateway-providers. gateway-router
 * depends only on this port, never on a concrete adapter, so swapping or
 * adding a provider requires zero gateway-router changes.
 */
public interface ProviderAdapter {

    /** The name this adapter is registered under in routing.yaml (e.g. "mock-primary"). */
    String providerName();

    ProviderResponse invoke(ChatCompletionRequest request);

    Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request);

    /**
     * Not every provider has an embeddings API (Anthropic does not), so
     * this defaults to a clean refusal rather than forcing every adapter
     * to implement it; the router fails over past a refusal.
     */
    default EmbeddingOutcome embed(EmbeddingRequest request) {
        return EmbeddingOutcome.unsupportedBy(providerName());
    }

    /**
     * The provider's own count of the request's input tokens. Empty when
     * the provider has no counting API or the call failed for any reason;
     * counting is advisory, so failure is never an error to the caller.
     */
    default OptionalInt countInputTokens(ChatCompletionRequest request) {
        return OptionalInt.empty();
    }

    /** This provider's batch API, empty when it has none (the default). */
    default Optional<BatchCapability> batches() {
        return Optional.empty();
    }

    /**
     * This provider's batch API as the given API key reaches it -
     * with the key's own provider credential when it brings one. Null for
     * an unauthenticated caller. Defaults to {@link #batches()}.
     */
    default Optional<BatchCapability> batches(String apiKeyId) {
        return batches();
    }

    /**
     * Whether calls made for this API key go to the provider with a
     * credential of the caller's own instead of the gateway's. A limit
     * the provider puts on such a credential is that caller's alone. Null
     * for an unauthenticated caller. False by default.
     */
    default boolean usesKeyOfCaller(String apiKeyId) {
        return false;
    }
}
