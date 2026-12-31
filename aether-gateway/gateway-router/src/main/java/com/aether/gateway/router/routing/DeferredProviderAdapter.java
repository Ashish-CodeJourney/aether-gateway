package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.context.CallerContext;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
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
 * <p>A build runs on a thread of its own, so it does not end with the
 * request that started it. Every call waits for what it finds out, held
 * to its own limit. A question that has no limit in time waits only for a
 * build that it started itself.
 *
 * <p>A build that takes longer than {@code RETRY_AFTER} may be a slow one
 * or may never end. So it goes on, and the next call starts one more
 * beside it. Only that second one is ever given up on for a newer one, and
 * each newer one is given twice the time.
 *
 * <p>Only a call builds the provider, because only a call has a limit in
 * time. Before it is built, nobody can say which parameters it ignores,
 * so whoever reports them asks again after the call, and a strict request
 * is checked here, once the provider is built and before it is called.
 */
final class DeferredProviderAdapter implements ProviderAdapter, BuiltByItsFirstCall {

    /** An executor for the reason given at {@code UpstreamCalls.CALL_THREADS}. */
    private static final ExecutorService BUILD_THREADS =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-provider-build-", 1).factory());

    /** Set on the thread of a build: a call that the build makes itself has no limit in time. */
    private static final ThreadLocal<Boolean> IS_BUILDING = ThreadLocal.withInitial(() -> false);

    private final String providerName;
    private final Supplier<ProviderAdapter> build;
    private final InstantSource clock;
    private final Consumer<String> warnings;
    private final ReentrantLock lock = new ReentrantLock();
    /** The builds under way, two at most and the oldest first. Guarded by the lock. */
    private final Deque<Build> underWay = new ArrayDeque<>();
    /** Opened by the next build that ends, for everybody who waits. Guarded by the lock. */
    private CountDownLatch answer = new CountDownLatch(1);
    private volatile ProviderAdapter built;
    private volatile Pending pending;

    private record Pending(ProviderProblem.Kind kind, String detail, Instant nextAttempt) {
    }

    private static final class Build {
        private final Duration patience;
        private final Instant overdueAt;
        private Future<?> task;

        private Build(Duration patience, Instant now) {
            this.patience = patience;
            this.overdueAt = now.plus(patience);
        }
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

    /** For a call, which has a limit in time: waits for the build, whoever started it. */
    private Optional<ProviderAdapter> adapter() {
        if (IS_BUILDING.get()) {
            return adapterWithoutWaiting();
        }
        if (!isOver(buildToWaitFor(true))) {
            throw new CancellationException("the caller stopped waiting for provider '" + providerName + "' to be built");
        }
        return Optional.ofNullable(built);
    }

    /** For a question without a limit in time: never waits for another caller's build. */
    private Optional<ProviderAdapter> adapterWithoutWaiting() {
        isOver(buildToWaitFor(false));
        return Optional.ofNullable(built);
    }

    private boolean mayBuildNow() {
        return built == null && !clock.instant().isBefore(pending.nextAttempt());
    }

    private Optional<CountDownLatch> buildToWaitFor(boolean hasALimit) {
        if (!mayBuildNow()) {
            return Optional.empty();
        }
        lock.lock();
        try {
            // Another build may have ended since.
            if (!mayBuildNow()) {
                return Optional.empty();
            }
            boolean starts = underWay.isEmpty() || hasALimit && !clock.instant().isBefore(underWay.getLast().overdueAt);
            if (starts) {
                startABuild();
            }
            return starts || hasALimit ? Optional.of(answer) : Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    /** False when the caller was interrupted before it was; the caller stays interrupted. */
    private static boolean isOver(Optional<CountDownLatch> build) {
        try {
            if (build.isPresent()) {
                build.get().await();
            }
            return true;
        } catch (InterruptedException callerGone) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void startABuild() {
        Duration patience = underWay.isEmpty() ? ProviderAddressGuard.RETRY_AFTER : underWay.getLast().patience.multipliedBy(2);
        if (underWay.size() == 2) {
            underWay.removeLast().task.cancel(true);
        }
        Build next = new Build(patience, clock.instant());
        CallerContext caller = CallerContext.capture();
        next.task = BUILD_THREADS.submit(() -> run(next, caller));
        underWay.addLast(next);
    }

    /** Whatever the build throws is its result: an error that was not passed on would leave everybody waiting. */
    private void run(Build build, CallerContext caller) {
        IS_BUILDING.set(true);
        ProviderAdapter adapter;
        try {
            adapter = Objects.requireNonNull(caller.get(this.build), "no adapter");
        } catch (Throwable failure) {
            failed(build, failure);
            return;
        }
        succeeded(build, adapter);
    }

    private void succeeded(Build build, ProviderAdapter adapter) {
        lock.lock();
        try {
            if (built == null) {
                built = adapter;
            }
            underWay.remove(build);
            underWay.forEach(other -> other.task.cancel(true));
            underWay.clear();
            answer.countDown();
        } finally {
            lock.unlock();
        }
    }

    private void failed(Build build, Throwable failure) {
        lock.lock();
        try {
            // One that was given up on says nothing about the provider.
            if (underWay.remove(build)) {
                try {
                    stillNotBuilt(failure, clock.instant().plus(ProviderAddressGuard.RETRY_AFTER));
                } finally {
                    answer.countDown();
                    answer = new CountDownLatch(1);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private void stillNotBuilt(Throwable failure, Instant nextAttempt) {
        switch (failure) {
            case UnresolvableProviderHostException e ->
                    pending = new Pending(ProviderProblem.Kind.ADDRESS_UNVERIFIED, e.getMessage(), nextAttempt);
            case SsrfProtectionException e -> stillNotBuilt(ProviderProblem.Kind.ADDRESS_REFUSED, e.getMessage(), nextAttempt);
            default -> stillNotBuilt(ProviderProblem.Kind.ADDRESS_UNVERIFIED,
                    "Provider '" + providerName + "' could not be built: " + failure, nextAttempt);
        }
    }

    private void stillNotBuilt(ProviderProblem.Kind kind, String detail, Instant nextAttempt) {
        boolean isNews = !detail.equals(pending.detail());
        pending = new Pending(kind, detail, nextAttempt);
        if (isNews) {
            warnings.accept(detail + ". The provider is not called: requests routed to it fail with provider_unreachable"
                    + " and move to the next provider in the chain.");
        }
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
        return callable(request, adapter()).map(adapter -> adapter.invoke(request)).orElseGet(() -> unreachable().asProviderError());
    }

    @Override
    public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        return mayBuildNow()
                ? PreparedStream.after(() -> callable(request, adapter()), adapter -> stream(request, adapter))
                : stream(request, callable(request, Optional.ofNullable(built)));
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

    /** The adapter, if there is one by now, unless this call may not be made with it. */
    private Optional<ProviderAdapter> callable(ChatCompletionRequest request, Optional<ProviderAdapter> adapter) {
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
