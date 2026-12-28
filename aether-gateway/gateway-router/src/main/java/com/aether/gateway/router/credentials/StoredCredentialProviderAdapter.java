package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * A provider whose API key lives in the encrypted credential
 * store. The key is looked up on every call, so a rotation through the
 * admin API applies to the next request with no restart; the underlying
 * adapter is rebuilt only when the key's SHA-256 digest changes. The
 * plaintext key exists only in memory, inside the built adapter.
 *
 * <p>What a missing credential means depends on whose it is. A
 * caller's own mapped credential that has gone fails the call,
 * so the request is never quietly billed to another key. The provider's
 * own ({@link #passingOverWhenMissing}) answers
 * {@code provider_credentials_missing}, and the router moves on to the
 * next chain member.
 */
public final class StoredCredentialProviderAdapter implements ProviderAdapter {

    private record Built(byte[] digest, ProviderAdapter adapter) {
    }

    private final String providerName;
    private final String credentialsRef;
    private final Function<String, Optional<String>> secrets;
    private final Function<String, ProviderAdapter> build;
    private final boolean passOverWhenMissing;
    private final AtomicReference<Built> current = new AtomicReference<>();

    public StoredCredentialProviderAdapter(String providerName, String credentialsRef,
                                           Function<String, Optional<String>> secrets, Function<String, ProviderAdapter> build) {
        this(providerName, credentialsRef, secrets, build, false);
    }

    private StoredCredentialProviderAdapter(String providerName, String credentialsRef, Function<String, Optional<String>> secrets,
                                            Function<String, ProviderAdapter> build, boolean passOverWhenMissing) {
        this.providerName = providerName;
        this.credentialsRef = credentialsRef;
        this.secrets = secrets;
        this.build = build;
        this.passOverWhenMissing = passOverWhenMissing;
    }

    /** For the credential a provider itself references: one that does not exist, or cannot be read, is a provider with no credentials. */
    public static StoredCredentialProviderAdapter passingOverWhenMissing(String providerName, String credentialsRef,
                                                                         Function<String, Optional<String>> secrets,
                                                                         Function<String, ProviderAdapter> build) {
        return new StoredCredentialProviderAdapter(providerName, credentialsRef, secrets, build, true);
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return delegate().invoke(request);
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return delegate().invokeStreaming(request);
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return delegate().ignoredParameters(request);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return delegate().embed(request);
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return delegate().countInputTokens(request);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return delegate().batches();
    }

    private ProviderAdapter delegate() {
        Optional<String> stored = passOverWhenMissing ? secretIfReadable() : secrets.apply(credentialsRef);
        if (stored.isEmpty() && passOverWhenMissing) {
            return new CredentialsMissingProviderAdapter(providerName);
        }
        String secret = stored.orElseThrow(() -> new ProviderCredentialUnavailableException(providerName, credentialsRef));
        byte[] digest = sha256(secret);
        Built built = current.get();
        if (built != null && MessageDigest.isEqual(built.digest(), digest)) {
            return built.adapter();
        }
        Built fresh = new Built(digest, build.apply(secret));
        current.set(fresh);
        return fresh.adapter();
    }

    private Optional<String> secretIfReadable() {
        try {
            return secrets.apply(credentialsRef);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static byte[] sha256(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable in this JVM", e);
        }
    }
}
