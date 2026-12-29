package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;

/**
 * Every way of reaching a provider goes through its
 * {@link ProviderAddressGuard} first. While the provider's host is
 * unverified or refused nothing is sent: the call answers
 * {@code 502 provider_unreachable}, which the router retries and fails
 * over like any other unreachable provider, and the provider offers no
 * batch API.
 */
public final class AddressCheckedProviderAdapter implements ProviderAdapter, BuiltByItsFirstCall {

    private final ProviderAdapter delegate;
    private final ProviderAddressGuard guard;

    AddressCheckedProviderAdapter(ProviderAdapter delegate, ProviderAddressGuard guard) {
        this.delegate = delegate;
        this.guard = guard;
    }

    /** The adapter that makes the calls once the address check has passed. */
    public ProviderAdapter delegate() {
        return delegate;
    }

    @Override
    public boolean isYetToBeBuilt() {
        return BuiltByItsFirstCall.isYetToBeBuilt(delegate);
    }

    @Override
    public String providerName() {
        return delegate.providerName();
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        ProviderAddressGuard.Verdict verdict = guard.check();
        return verdict.allowsCalls() ? delegate.invoke(request) : unreachable(verdict).asProviderError();
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return guard.withoutLookup()
                .map(verdict -> stream(request, verdict))
                .orElseGet(() -> PreparedStream.after(guard::check, verdict -> stream(request, verdict)));
    }

    private Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request, ProviderAddressGuard.Verdict verdict) {
        return verdict.allowsCalls()
                ? delegate.invokeStreaming(request)
                : JdkFlowAdapter.publisherToFlowPublisher(Flux.error(() -> unreachable(verdict).asStreamException()));
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return delegate.ignoredParameters(request);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        ProviderAddressGuard.Verdict verdict = guard.check();
        return verdict.allowsCalls() ? delegate.embed(request) : unreachable(verdict).asEmbeddingFailure();
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return guard.check().allowsCalls() ? delegate.countInputTokens(request) : OptionalInt.empty();
    }

    @Override
    public Optional<BatchCapability> batches() {
        return guard.check().allowsCalls() ? delegate.batches() : Optional.empty();
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return guard.check().allowsCalls() ? delegate.batches(apiKeyId) : Optional.empty();
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return delegate.usesKeyOfCaller(apiKeyId);
    }

    private static UpstreamFailure unreachable(ProviderAddressGuard.Verdict verdict) {
        return UpstreamFailure.unreachable(verdict.detail());
    }
}
