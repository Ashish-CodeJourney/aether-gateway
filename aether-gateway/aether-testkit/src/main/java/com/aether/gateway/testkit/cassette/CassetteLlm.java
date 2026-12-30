package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;
import com.aether.gateway.testkit.SimulatedProvider;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Flow;

/**
 * A provider backed by a cassette: give it to an {@code AetherTestGateway}
 * in place of a {@code MockLlm}. In replay it answers from the cassette
 * and never touches the adapter it stands in for. When the session is
 * recording it passes every call to that adapter and records the
 * exchange. Get one from {@link CassetteSession#provider}.
 */
public final class CassetteLlm implements ProviderAdapter, SimulatedProvider, BuiltByItsFirstCall {

    private final CassetteSession session;
    private final String providerName;
    private final Optional<ProviderAdapter> live;

    CassetteLlm(CassetteSession session, String providerName, Optional<ProviderAdapter> live) {
        this.session = session;
        this.providerName = providerName;
        this.live = live;
    }

    @Override
    public String providerName() {
        return providerName;
    }

    /** True in replay, where nothing leaves the process; false while recording. */
    @Override
    public boolean simulated() {
        return !session.recording();
    }

    /** While recording, whether the live adapter's provider is yet to be built; never in replay. */
    @Override
    public boolean isYetToBeBuilt() {
        return recordingFrom().filter(BuiltByItsFirstCall::isYetToBeBuilt).isPresent();
    }

    /** In replay, what the recorded provider ignored: nothing for a request that was not recorded. */
    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return recordingFrom()
                .map(adapter -> adapter.ignoredParameters(request))
                .orElseGet(() -> session.ignoredParameters(providerName, request));
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return session.chat(providerName, AskedRequest.of(request), () -> live.orElseThrow().invoke(session.asTheProviderKnowsIt(request)),
                () -> live.orElseThrow().ignoredParameters(request));
    }

    @Override
    public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return session.stream(providerName, AskedRequest.of(request),
                () -> live.orElseThrow().invokeStreaming(session.asTheProviderKnowsIt(request)),
                () -> live.orElseThrow().ignoredParameters(request));
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return session.embed(providerName, request, () -> live.orElseThrow().embed(request));
    }

    /** Token counting is advisory and is not recorded: the live adapter's count while recording, none in replay. */
    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return recordingFrom().map(adapter -> adapter.countInputTokens(request)).orElse(OptionalInt.empty());
    }

    /** Batches are not recorded: the live adapter's while recording, none in replay. */
    @Override
    public Optional<BatchCapability> batches() {
        return recordingFrom().flatMap(ProviderAdapter::batches);
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return recordingFrom().flatMap(adapter -> adapter.batches(apiKeyId));
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return recordingFrom().filter(adapter -> adapter.usesKeyOfCaller(apiKeyId)).isPresent();
    }

    private Optional<ProviderAdapter> recordingFrom() {
        return session.recording() ? live : Optional.empty();
    }
}
