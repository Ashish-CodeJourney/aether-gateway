package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.stream.Collectors;

/**
 * Normalises a request, invokes a specific named provider, and
 * normalises the response/stream back to domain types. One instance
 * exists per configured provider; the built-in ones are
 * implemented in gateway-providers. gateway-router
 * depends only on this port, never on a concrete adapter, so swapping or
 * adding a provider requires zero gateway-router changes.
 */
public interface ProviderAdapter {

    /** What an adapter that does not override {@link #ignoredParameters} is taken to leave out. */
    Set<RequestParameter> PARAMETERS_AN_OLDER_ADAPTER_DOES_NOT_KNOW = Set.of(
            RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS,
            RequestParameter.PARALLEL_TOOL_CALLS);

    /** The name this adapter is registered under in routing.yaml (e.g. "mock-primary"). */
    String providerName();

    ProviderResponse invoke(ChatCompletionRequest request);

    Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request);

    /**
     * The parameters {@code request} asks for that this provider has no
     * equivalent for. A call with the same request leaves them out
     * rather than failing, and the router reports them, or passes over
     * this provider when the request is
     * {@linkplain com.aether.gateway.core.domain.GenerationOptions#strict() strict}.
     *
     * <p>A strict request asks for its values as they are. For one, a
     * parameter whose value the adapter would change to fit the
     * provider's range belongs in the answer too.
     *
     * <p>Override it to say what the adapter really does. The default is
     * for an adapter written before the penalties, {@code logit_bias}
     * and {@code parallel_tool_calls} existed: it cannot be sending
     * those, and is taken to honour the older parameters.
     */
    default Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return RequestParameter.askedForBy(request).stream()
                .filter(PARAMETERS_AN_OLDER_ADAPTER_DOES_NOT_KNOW::contains)
                .collect(Collectors.toUnmodifiableSet());
    }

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
