package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.context.CallerContext;
import com.aether.gateway.core.domain.timeout.SilenceLimit;
import com.aether.gateway.router.routing.BuiltByItsFirstCall.WouldIgnoreParameterException;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.exception.AcquirePermissionCancelledException;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Makes one call to a provider under the
 * provider's bulkhead and circuit breaker and under a limit in time,
 * whatever the adapter does. It is the router's own guard: the built-in
 * adapters also bound their HTTP calls, but an adapter from a custom
 * {@code ProviderAdapterFactory} may bound nothing, and a request must
 * not hang on it either.
 *
 * <p>There are two ways of keeping time.
 *
 * <p>{@link #cutOnTime()} is what the gateway and the starter use. A
 * blocking call runs on a virtual thread of its own while the caller
 * waits no longer than the limit. When the limit passes the caller gets
 * {@link TimedOut} at once and the call's thread is interrupted, which
 * is what cancels the HTTP call underneath and closes its connection.
 * What the caller's thread knows about the request, such as the current
 * span, is known on the call's thread too ({@link CallerContext}).
 * The same happens when the caller itself is interrupted because its
 * client went away ({@link Cancelled}). The bulkhead slot is given back
 * when the upstream call has really ended, not when the caller stopped
 * waiting: an adapter that ignores the interrupt keeps its slot, so the
 * bulkhead goes on saying how many calls are truly in flight. A stream
 * is bounded on its first chunk and on the gap between chunks by a
 * {@link SilenceLimit}, which counts only time in which the reader was
 * waiting for a chunk; cutting it cancels the upstream subscription.
 *
 * <p>{@link #judgedOn(LongSupplier)} is for a clock that is not the
 * wall clock, such as the TestKit's virtual one. Nothing can wait on
 * such a clock, so the call runs on the caller's thread and is judged
 * when it returns: one that took longer than its limit on that clock is
 * a timeout all the same and its answer is thrown away. Nothing sleeps.
 */
final class UpstreamCalls {

    /**
     * A new virtual thread for every call. It is an executor, and the
     * thread is not started directly, because tracing agents such as
     * OpenTelemetry's carry the current span to what an executor runs and
     * not to a thread that is just started.
     */
    private static final Executor CALL_THREADS =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-upstream-call-", 1).factory());

    private final LongSupplier nanoClock;
    private final boolean cutsOnTime;
    private final Optional<SimulatedTime> simulated;

    private UpstreamCalls(LongSupplier nanoClock, boolean cutsOnTime, Optional<SimulatedTime> simulated) {
        this.nanoClock = nanoClock;
        this.cutsOnTime = cutsOnTime;
        this.simulated = simulated;
    }

    static UpstreamCalls cutOnTime() {
        return new UpstreamCalls(System::nanoTime, true, Optional.empty());
    }

    static UpstreamCalls judgedOn(LongSupplier nanoClock) {
        return new UpstreamCalls(nanoClock, false, Optional.empty());
    }

    /** As {@link #judgedOn}, on a clock the waits before a retry can be spent on. */
    static UpstreamCalls simulatedOn(SimulatedTime time) {
        return new UpstreamCalls(time, false, Optional.of(time));
    }

    LongSupplier nanoClock() {
        return nanoClock;
    }

    /** The attempt took longer than its limit. Already counted against the provider's circuit breaker. */
    static final class TimedOut extends RuntimeException {
        private TimedOut() {
            super("the provider did not answer within the attempt's limit", null, false, false);
        }
    }

    /** The caller stopped waiting, so the upstream call was cancelled. Nothing is held against the provider. */
    static final class Cancelled extends RuntimeException {
        private final boolean whileCallingTheProvider;

        private Cancelled(boolean whileCallingTheProvider) {
            super("the caller stopped waiting for the provider", null, false, false);
            this.whileCallingTheProvider = whileCallingTheProvider;
        }

        /** False when the caller had gone before the provider was called at all. */
        boolean whileCallingTheProvider() {
            return whileCallingTheProvider;
        }
    }

    /**
     * Calls the provider and returns its answer. {@code blamedOnProvider}
     * names the failure an answer stands for when it is one the breaker
     * should count, since adapters return failures as values. An answer
     * that {@code notTheProvidersHealth} accepts (the provider had no
     * credentials to be called with, or forbade this one call) gives the
     * breaker its permission back and records neither a success nor a
     * failure.
     *
     * @throws io.github.resilience4j.bulkhead.BulkheadFullException when the provider has no free slot
     * @throws CallNotPermittedException when the provider's circuit is open
     * @throws TimedOut when the call took longer than {@code limit}
     * @throws WouldIgnoreParameterException when the provider was not called because of a parameter it would ignore
     * @throws Cancelled when the caller was interrupted, before the call or while waiting for it
     */
    <T> T call(Supplier<T> upstream, Bulkhead bulkhead, CircuitBreaker breaker, Duration limit,
               Function<T, Optional<Throwable>> blamedOnProvider, Predicate<T> notTheProvidersHealth) {
        if (Thread.currentThread().isInterrupted()) {
            throw new Cancelled(false);
        }
        try {
            bulkhead.acquirePermission();
        } catch (AcquirePermissionCancelledException interruptedWhileWaitingForASlot) {
            throw new Cancelled(false);
        }
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException circuitOpen) {
            bulkhead.onComplete();
            throw circuitOpen;
        }
        long started = breaker.getCurrentTimestamp();
        T answer;
        try {
            answer = cutsOnTime ? onAThreadOfItsOwn(upstream, bulkhead, limit) : onTheCallersThread(upstream, bulkhead, limit);
        } catch (Cancelled | WouldIgnoreParameterException notTheProvidersHealthEither) {
            breaker.releasePermission();
            throw notTheProvidersHealthEither;
        } catch (RuntimeException | Error failure) {
            breaker.onError(breaker.getCurrentTimestamp() - started, breaker.getTimestampUnit(), failure);
            throw failure;
        }
        if (notTheProvidersHealth.test(answer)) {
            breaker.releasePermission();
            return answer;
        }
        long took = breaker.getCurrentTimestamp() - started;
        blamedOnProvider.apply(answer).ifPresentOrElse(
                failure -> breaker.onError(took, breaker.getTimestampUnit(), failure),
                () -> breaker.onResult(took, breaker.getTimestampUnit(), answer));
        return answer;
    }

    private <T> T onTheCallersThread(Supplier<T> upstream, Bulkhead bulkhead, Duration limit) {
        long started = nanoClock.getAsLong();
        T answer;
        try {
            answer = upstream.get();
        } catch (CancellationException givenUpOn) {
            throw Thread.currentThread().isInterrupted() ? new Cancelled(true) : givenUpOn;
        } finally {
            bulkhead.onComplete();
        }
        if (nanoClock.getAsLong() - started > limit.toNanos()) {
            throw new TimedOut();
        }
        return answer;
    }

    private static <T> T onAThreadOfItsOwn(Supplier<T> upstream, Bulkhead bulkhead, Duration limit) {
        CompletableFuture<T> answer = new CompletableFuture<>();
        CallerContext caller = CallerContext.capture();
        InterruptibleCall call = new InterruptibleCall();
        CALL_THREADS.execute(() -> {
            call.begins();
            T value = null;
            Throwable failure = null;
            try {
                value = caller.get(upstream);
            } catch (Throwable thrown) {
                failure = thrown;
            }
            // Given back before the caller is woken, so a caller that
            // goes straight on to its next call finds the slot free.
            bulkhead.onComplete();
            if (failure == null) {
                answer.complete(value);
            } else {
                answer.completeExceptionally(failure);
            }
        });
        try {
            return answer.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException tooLate) {
            call.giveUp();
            throw new TimedOut();
        } catch (InterruptedException callerGone) {
            call.giveUp();
            Thread.currentThread().interrupt();
            throw new Cancelled(true);
        } catch (ExecutionException thrownByTheCall) {
            throw rethrown(thrownByTheCall.getCause());
        }
    }

    /** Whether waits are made on simulated time, where requests do not run at once and nothing has to be spread out. */
    boolean isSimulated() {
        return simulated.isPresent();
    }

    /**
     * Waits before a retry. On simulated time the clock is moved on
     * instead.
     *
     * @throws Cancelled when the caller is interrupted before or during the wait; it stays interrupted
     */
    void waitBeforeARetry(Duration wait) {
        if (simulated.isPresent()) {
            simulated.get().pass(wait);
            return;
        }
        try {
            Thread.sleep(wait);
        } catch (InterruptedException callerGone) {
            Thread.currentThread().interrupt();
            throw new Cancelled(false);
        }
    }

    /** The streaming counterpart of {@link #waitBeforeARetry}: completes when the wait is over. */
    Mono<Long> waitedBeforeARetry(Duration wait) {
        return simulated
                .map(time -> Mono.<Long>fromRunnable(() -> time.pass(wait)))
                .orElseGet(() -> Mono.delay(wait));
    }

    private static RuntimeException rethrown(Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        return (RuntimeException) unchecked(cause);
    }

    /** What an adapter threw, as the caller gets it: a checked exception inside an {@code IllegalStateException}. */
    static Throwable unchecked(Throwable thrown) {
        return thrown instanceof RuntimeException || thrown instanceof Error ? thrown : new IllegalStateException(thrown);
    }

    /**
     * The stream, ended with {@code firstChunkTimeout} if its first
     * chunk does not come within {@code firstChunk} of
     * {@code startedNanos} and with {@code idleTimeout} if any later
     * chunk is more than {@code idle} after the one before it. Ending it
     * cancels the upstream subscription. When time is cut on the wall
     * clock, only the time in which the reader was waiting for a chunk
     * counts, so a reader that is slow, or has stopped reading, is not
     * taken for a provider that has gone silent.
     *
     * <p>Whoever ends the stream first decides how it ended. The HTTP
     * client under an adapter may answer a cancellation with a failure of
     * its own, even before the cancel has returned; once the stream was
     * cut, or its reader has gone away, that failure is dropped, so it can
     * neither replace the timeout nor be held against the provider.
     */
    <T> Flux<T> bounded(Flow.Publisher<T> stream, long startedNanos, Duration firstChunk, Duration idle,
                        Supplier<? extends Throwable> firstChunkTimeout, Supplier<? extends Throwable> idleTimeout) {
        return cutsOnTime
                ? cutOnTime(stream, startedNanos, firstChunk, idle, firstChunkTimeout, idleTimeout)
                : judgedAtEachChunk(JdkFlowAdapter.flowPublisherToFlux(stream), startedNanos, firstChunk, idle, firstChunkTimeout, idleTimeout);
    }

    private <T> Flux<T> cutOnTime(Flow.Publisher<T> stream, long startedNanos, Duration firstChunk, Duration idle,
                                  Supplier<? extends Throwable> firstChunkTimeout, Supplier<? extends Throwable> idleTimeout) {
        return Flux.defer(() -> {
            Duration leftForTheFirst = firstChunk.minusNanos(Math.max(0, nanoClock.getAsLong() - startedNanos));
            return JdkFlowAdapter.flowPublisherToFlux(SilenceLimit.on(stream,
                    leftForTheFirst.isNegative() ? Duration.ZERO : leftForTheFirst, idle, firstChunkTimeout, idleTimeout));
        });
    }

    private <T> Flux<T> judgedAtEachChunk(Flux<T> stream, long startedNanos, Duration firstChunk, Duration idle,
                                          Supplier<? extends Throwable> firstChunkTimeout, Supplier<? extends Throwable> idleTimeout) {
        return Flux.defer(() -> {
            AtomicLong previousChunkAt = new AtomicLong(Long.MIN_VALUE);
            AtomicBoolean givenUp = new AtomicBoolean();
            return stream
                    .onErrorResume(failure -> givenUp.get(), answerToTheCancellation -> Flux.never())
                    .<T>handle((chunk, sink) -> {
                        long now = nanoClock.getAsLong();
                        long previous = previousChunkAt.getAndSet(now);
                        if (previous == Long.MIN_VALUE && now - startedNanos > firstChunk.toNanos()) {
                            givenUp.set(true);
                            sink.error(firstChunkTimeout.get());
                        } else if (previous != Long.MIN_VALUE && now - previous > idle.toNanos()) {
                            givenUp.set(true);
                            sink.error(idleTimeout.get());
                        } else {
                            sink.next(chunk);
                        }
                    })
                    .doOnCancel(() -> givenUp.set(true));
        });
    }
}
