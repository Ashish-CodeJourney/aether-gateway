package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.function.Supplier;

/**
 * What the application gets when it asks its routing repository for a
 * provider itself, past the router the test answers for. It leads to the
 * real one only while {@code whileRecording} gives it.
 */
record OutOfReachProvider(String providerName, Supplier<Optional<ProviderAdapter>> whileRecording) implements ProviderAdapter, BuiltByItsFirstCall {

    @Override
    public boolean isYetToBeBuilt() {
        return whileRecording.get().filter(BuiltByItsFirstCall::isYetToBeBuilt).isPresent();
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return real().ignoredParameters(request);
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return real().usesKeyOfCaller(apiKeyId);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return real().invoke(request);
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return real().invokeStreaming(request);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return real().embed(request);
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return real().countInputTokens(request);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return real().batches();
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return real().batches(apiKeyId);
    }

    private ProviderAdapter real() {
        return whileRecording.get().orElseThrow(() -> new IllegalStateException("No provider is called under @AetherSpringTest, and the application asked "
                + "provider \"" + providerName + "\" itself, through RoutingPolicyRepository. The test answers what goes through Aether's router: "
                + "call ChatCompletionUseCase, ChatStreamUseCase or EmbeddingUseCase, or give this test a bean of its own in place of the one that asks."));
    }
}
