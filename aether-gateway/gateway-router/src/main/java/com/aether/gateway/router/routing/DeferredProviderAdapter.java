package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A provider that could not be built when the routing file
 * was first loaded because a host its adapter checks while it is built
 * (an Azure or Vertex token endpoint) did not resolve. Building is tried
 * again before calls, at most once per
 * {@link ProviderAddressGuard#RETRY_AFTER}; until it succeeds nothing is
 * sent and every call answers {@code 502 provider_unreachable}. The
 * build runs the same checks it ran at load, so a token endpoint that
 * turns out to be on a forbidden address is still refused. One caller
 * at a time tries the build; the others are answered at once.
 */
final class DeferredProviderAdapter implements ProviderAdapter {

    private final String providerName;
    private final Supplier<ProviderAdapter> build;
    private final InstantSource clock;
    private final Consumer<String> warnings;
    private final ReentrantLock building = new ReentrantLock();
    private volatile ProviderAdapter built;
    private volatile Pending pending;

    private record Pending(ProviderProblem.Kind kind, String detail, Instant nextAttempt) {
    }

    DeferredProviderAdapter(String providerName, Supplier<ProviderAdapter> build, InstantSource clock, Consumer<String> warnings,
                            String detailAtLoad) {
        this.providerName = providerName;
        this.build = build;
        this.clock = clock;
        this.warnings = warnings;
        this.pending = new Pending(ProviderProblem.Kind.ADDRESS_UNVERIFIED, detailAtLoad,
                clock.instant().plus(ProviderAddressGuard.RETRY_AFTER));
    }

    Optional<ProviderProblem> problem() {
        return adapter().isPresent()
                ? Optional.empty()
                : Optional.of(new ProviderProblem(providerName, pending.kind(), pending.detail()));
    }

    private Optional<ProviderAdapter> adapter() {
        if (built != null) {
            return Optional.of(built);
        }
        if (clock.instant().isBefore(pending.nextAttempt()) || !building.tryLock()) {
            return Optional.empty();
        }
        try {
            Instant now = clock.instant();
            if (built == null && !now.isBefore(pending.nextAttempt())) {
                tryToBuild(now);
            }
            return Optional.ofNullable(built);
        } finally {
            building.unlock();
        }
    }

    private void tryToBuild(Instant now) {
        Instant nextAttempt = now.plus(ProviderAddressGuard.RETRY_AFTER);
        try {
            built = build.get();
        } catch (UnresolvableProviderHostException e) {
            pending = new Pending(ProviderProblem.Kind.ADDRESS_UNVERIFIED, e.getMessage(), nextAttempt);
        } catch (SsrfProtectionException e) {
            stillNotBuilt(ProviderProblem.Kind.ADDRESS_REFUSED, e.getMessage(), nextAttempt);
        } catch (RuntimeException e) {
            stillNotBuilt(ProviderProblem.Kind.ADDRESS_UNVERIFIED, "Provider '" + providerName + "' could not be built: " + e, nextAttempt);
        }
    }

    private void stillNotBuilt(ProviderProblem.Kind kind, String detail, Instant nextAttempt) {
        if (!detail.equals(pending.detail())) {
            warnings.accept(detail + ". The provider is not called: requests routed to it fail with provider_unreachable"
                    + " and move to the next provider in the chain.");
        }
        pending = new Pending(kind, detail, nextAttempt);
    }

    private UpstreamFailure unreachable() {
        return UpstreamFailure.unreachable(pending.detail());
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        return adapter().map(adapter -> adapter.invoke(request)).orElseGet(() -> unreachable().asProviderError());
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return adapter().map(adapter -> adapter.invokeStreaming(request))
                .orElseGet(() -> JdkFlowAdapter.publisherToFlowPublisher(Flux.error(() -> unreachable().asStreamException())));
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return adapter().map(adapter -> adapter.ignoredParameters(request)).orElseGet(Set::of);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return adapter().map(adapter -> adapter.embed(request)).orElseGet(() -> unreachable().asEmbeddingFailure());
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return adapter().map(adapter -> adapter.countInputTokens(request)).orElseGet(OptionalInt::empty);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return adapter().flatMap(ProviderAdapter::batches);
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return adapter().flatMap(adapter -> adapter.batches(apiKeyId));
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return adapter().map(adapter -> adapter.usesKeyOfCaller(apiKeyId)).orElse(false);
    }
}
