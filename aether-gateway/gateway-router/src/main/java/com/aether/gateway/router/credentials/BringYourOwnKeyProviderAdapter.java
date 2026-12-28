package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Flow;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * "Bring your own provider key". When the calling API key is
 * mapped to a stored credential for this provider, the call goes upstream
 * with that credential; otherwise with the provider's own. A mapping to a
 * credential that no longer exists fails the call rather than quietly
 * billing the gateway's key, and so does a credential the provider
 * refuses: the call is not taken to another provider. {@link #batches(String)} applies the same
 * mapping to batch jobs; {@link #batches()} is the provider's own key.
 */
public final class BringYourOwnKeyProviderAdapter implements ProviderAdapter {

    private final ProviderAdapter providerDefault;
    private final BiFunction<String, String, Optional<String>> credentialFor;
    private final Function<String, Optional<String>> secrets;
    private final Function<String, ProviderAdapter> build;
    private final ConcurrentMap<String, StoredCredentialProviderAdapter> byCredential = new ConcurrentHashMap<>();

    public BringYourOwnKeyProviderAdapter(ProviderAdapter providerDefault, BiFunction<String, String, Optional<String>> credentialFor,
                                          Function<String, Optional<String>> secrets, Function<String, ProviderAdapter> build) {
        this.providerDefault = providerDefault;
        this.credentialFor = credentialFor;
        this.secrets = secrets;
        this.build = build;
    }

    @Override
    public String providerName() {
        return providerDefault.providerName();
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        Payer payer = payerFor(request.attribution().apiKeyId());
        ProviderResponse response = payer.adapter().invoke(request);
        return payer.isTheCaller() && response instanceof ProviderResponse.ProviderError error
                ? endingTheRequestWhenTheKeyWasRefused(error)
                : response;
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        Payer payer = payerFor(request.attribution().apiKeyId());
        Flow.Publisher<ProviderResponse.StreamChunk> chunks = payer.adapter().invokeStreaming(request);
        return payer.isTheCaller()
                ? JdkFlowAdapter.publisherToFlowPublisher(JdkFlowAdapter.flowPublisherToFlux(chunks).onErrorMap(
                        ProviderStreamException.class, failure -> UpstreamFailure.from(failure).ofTheCallersKey().asStreamException()))
                : chunks;
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return payerFor(request.attribution().apiKeyId()).adapter().ignoredParameters(request);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        Payer payer = payerFor(request.apiKeyId());
        EmbeddingOutcome outcome = payer.adapter().embed(request);
        return payer.isTheCaller() && outcome instanceof EmbeddingOutcome.Failure failure
                ? new EmbeddingOutcome.Failure(endingTheRequestWhenTheKeyWasRefused(failure.error()))
                : outcome;
    }

    private static ProviderResponse.ProviderError endingTheRequestWhenTheKeyWasRefused(ProviderResponse.ProviderError error) {
        return UpstreamFailure.from(error).ofTheCallersKey().asProviderError();
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return payerFor(request.attribution().apiKeyId()).adapter().countInputTokens(request);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return providerDefault.batches();
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return payerFor(apiKeyId).adapter().batches();
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return apiKeyId != null && credentialFor.apply(apiKeyId, providerName()).isPresent();
    }

    /**
     * Whose key a call goes upstream with. It is looked up once for each
     * call, because the mapping can change while the provider is
     * answering and a refusal is about the key that was sent.
     */
    private record Payer(ProviderAdapter adapter, boolean isTheCaller) {
    }

    private Payer payerFor(String apiKeyId) {
        if (apiKeyId == null) {
            return new Payer(providerDefault, false);
        }
        return credentialFor.apply(apiKeyId, providerName())
                .map(credential -> new Payer(byCredential.computeIfAbsent(credential,
                        name -> new StoredCredentialProviderAdapter(providerName(), name, secrets, build)), true))
                .orElseGet(() -> new Payer(providerDefault, false));
    }
}
