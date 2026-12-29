package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;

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
 * billing the gateway's key. {@link #batches(String)} applies the same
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
        return delegateFor(request.attribution().apiKeyId()).invoke(request);
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return delegateFor(request.attribution().apiKeyId()).invokeStreaming(request);
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return delegateFor(request.attribution().apiKeyId()).ignoredParameters(request);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return delegateFor(request.apiKeyId()).embed(request);
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return delegateFor(request.attribution().apiKeyId()).countInputTokens(request);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return providerDefault.batches();
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return delegateFor(apiKeyId).batches();
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return apiKeyId != null && credentialFor.apply(apiKeyId, providerName()).isPresent();
    }

    private ProviderAdapter delegateFor(String apiKeyId) {
        if (apiKeyId == null) {
            return providerDefault;
        }
        return credentialFor.apply(apiKeyId, providerName())
                .<ProviderAdapter>map(credential -> byCredential.computeIfAbsent(credential,
                        name -> new StoredCredentialProviderAdapter(providerName(), name, secrets, build)))
                .orElse(providerDefault);
    }
}
