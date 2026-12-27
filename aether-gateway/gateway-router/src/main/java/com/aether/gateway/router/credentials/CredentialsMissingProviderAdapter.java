package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.concurrent.Flow;

/**
 * Issue #198: stands in for a provider the gateway has no credentials
 * for. It never calls upstream; every call answers
 * {@code 401 provider_credentials_missing} with the reason, which names
 * the missing variable or stored credential and never a value. The
 * router passes over it to the next chain member.
 */
public final class CredentialsMissingProviderAdapter implements ProviderAdapter {

    private final String providerName;
    private final UpstreamFailure failure;

    public CredentialsMissingProviderAdapter(String providerName, String reason) {
        this.providerName = providerName;
        this.failure = UpstreamFailure.credentialsMissing(reason);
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
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return failure.asEmbeddingFailure();
    }
}
