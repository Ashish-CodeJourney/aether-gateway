package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.Set;
import java.util.concurrent.Flow;

/**
 * Stands in for a provider the gateway has no credentials
 * for. It never calls upstream; every call answers
 * {@code 401 provider_credentials_missing}, and the router passes over
 * it to the next chain member. What the caller is told names the
 * provider only: which variable or stored credential is missing is for
 * the operator, in the startup warning and the provider status.
 */
public final class CredentialsMissingProviderAdapter implements ProviderAdapter {

    private final String providerName;
    private final UpstreamFailure failure;

    public CredentialsMissingProviderAdapter(String providerName) {
        this.providerName = providerName;
        this.failure = UpstreamFailure.credentialsMissing("No credentials configured for provider '" + providerName + "'");
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return failure.asProviderError();
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return JdkFlowAdapter.publisherToFlowPublisher(Flux.error(failure::asStreamException));
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return Set.of();
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return failure.asEmbeddingFailure();
    }
}
