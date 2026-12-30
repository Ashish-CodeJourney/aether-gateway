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
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.Flow;
import java.util.function.BooleanSupplier;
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
 * turns out to be on a forbidden address is still refused.
 *
 * <p>One caller at a time tries the build. A call that comes meanwhile
 * waits for it, held to its own limit, and takes what it finds out. A
 * question that has no limit in time does not wait for it.
 *
 * <p>Only a call builds the provider, because only a call has a limit in
 * time. Before it is built, nobody can say which parameters it ignores,
 * so whoever reports them asks again after the call, and a strict request
 * is checked here, once the provider is built and before it is called.
 */
final class DeferredProviderAdapter implements ProviderAdapter, BuiltByItsFirstCall {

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
        return adapterWithoutWaiting().isPresent()
                ? Optional.empty()
                : Optional.of(new ProviderProblem(providerName, pending.kind(), pending.detail()));
    }

    /** For a call, which has a limit in time: waits while another caller builds. */
    private Optional<ProviderAdapter> adapter() {
        return adapter(this::waitForMyTurn);
    }

    /** For a question without a limit in time: never waits for another caller's build. */
    private Optional<ProviderAdapter> adapterWithoutWaiting() {
        return adapter(building::tryLock);
    }

    private Optional<ProviderAdapter> adapter(BooleanSupplier turn) {
        if (built != null) {
            return Optional.of(built);
        }
        Pending known = pending;
        if (clock.instant().isBefore(known.nextAttempt()) || !turn.getAsBoolean()) {
            return Optional.empty();
        }
        try {
            // A build that failed during the wait has answered this caller too.
            if (built == null && pending == known) {
                tryToBuild(clock.instant());
            }
            return Optional.ofNullable(built);
        } finally {
            building.unlock();
        }
    }

    private boolean waitForMyTurn() {
        try {
            building.lockInterruptibly();
            return true;
        } catch (InterruptedException callerGone) {
            Thread.currentThread().interrupt();
            throw new CancellationException("the caller stopped waiting for provider '" + providerName + "' to be built");
        }
    }

    private void tryToBuild(Instant now) {
        Instant nextAttempt = now.plus(ProviderAddressGuard.RETRY_AFTER);
        try {
            built = build.get();
        } catch (RuntimeException e) {
            // The build of a call that was given up on says nothing about
            // the provider, so the next call may try at once.
            if (!Thread.currentThread().isInterrupted()) {
                stillNotBuilt(e, nextAttempt);
            }
        }
    }

    private void stillNotBuilt(RuntimeException failure, Instant nextAttempt) {
        switch (failure) {
            case UnresolvableProviderHostException e ->
                    pending = new Pending(ProviderProblem.Kind.ADDRESS_UNVERIFIED, e.getMessage(), nextAttempt);
            case SsrfProtectionException e -> stillNotBuilt(ProviderProblem.Kind.ADDRESS_REFUSED, e.getMessage(), nextAttempt);
            default -> stillNotBuilt(ProviderProblem.Kind.ADDRESS_UNVERIFIED,
                    "Provider '" + providerName + "' could not be built: " + failure, nextAttempt);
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
        return adapterFor(request).map(adapter -> adapter.invoke(request)).orElseGet(() -> unreachable().asProviderError());
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return mayBuildNow()
                ? PreparedStream.after(() -> adapterFor(request), adapter -> stream(request, adapter))
                : stream(request, adapterFor(request));
    }

    private boolean mayBuildNow() {
        return built == null && !clock.instant().isBefore(pending.nextAttempt());
    }

    private Flow.Publisher<ProviderResponse.StreamChunk> stream(ChatCompletionRequest request, Optional<ProviderAdapter> callable) {
        return callable.map(adapter -> adapter.invokeStreaming(request))
                .orElseGet(() -> JdkFlowAdapter.publisherToFlowPublisher(Flux.error(() -> unreachable().asStreamException())));
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        ProviderAdapter adapter = built;
        return adapter == null ? Set.of() : adapter.ignoredParameters(request);
    }

    @Override
    public boolean isYetToBeBuilt() {
        return built == null;
    }

    /** The adapter to make this call with, if there is one by now. */
    private Optional<ProviderAdapter> adapterFor(ChatCompletionRequest request) {
        Optional<ProviderAdapter> adapter = adapter();
        if (request.options().strict() && adapter.filter(found -> !ignoresNothing(found, request)).isPresent()) {
            throw new WouldIgnoreParameterException(providerName);
        }
        return adapter;
    }

    /** An adapter that cannot say fails the call itself, with the real reason. */
    private static boolean ignoresNothing(ProviderAdapter adapter, ChatCompletionRequest request) {
        try {
            return RequestParameter.askedForBy(request).isEmpty() || adapter.ignoredParameters(request).isEmpty();
        } catch (RuntimeException unknown) {
            return true;
        }
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return adapter().map(adapter -> adapter.embed(request)).orElseGet(() -> unreachable().asEmbeddingFailure());
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return adapterWithoutWaiting().map(adapter -> adapter.countInputTokens(request)).orElseGet(OptionalInt::empty);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return adapterWithoutWaiting().flatMap(ProviderAdapter::batches);
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return adapterWithoutWaiting().flatMap(adapter -> adapter.batches(apiKeyId));
    }

    /** True while nobody can say, so that a wait asked of one caller is not taken for everybody's. */
    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        ProviderAdapter adapter = built;
        return adapter == null || adapter.usesKeyOfCaller(apiKeyId);
    }
}
