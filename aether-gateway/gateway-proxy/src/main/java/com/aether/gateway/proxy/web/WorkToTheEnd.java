package com.aether.gateway.proxy.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoSink;
import reactor.core.scheduler.Scheduler;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Blocking work that is always finished, also when nobody waits for its
 * result any more. {@code Mono.fromCallable(...).subscribeOn(...)} would
 * interrupt the thread wherever it is when the client goes away, in the
 * middle of settling a quota or of writing the log too, and drop what the
 * work was about to say. Here only {@link Upstream#call} is interrupted.
 */
public final class WorkToTheEnd {

    private static final Logger log = LoggerFactory.getLogger(WorkToTheEnd.class);

    /** How long an upstream call that was given up on has to say what it used. */
    private static final Duration GRACE = Duration.ofSeconds(1);

    private WorkToTheEnd() {
    }

    /** The part of the work that is given up on when the client goes away. */
    static final class Upstream {
        private Thread calling;
        private boolean givenUp;

        /** Makes this call, or answers with {@code whenGivenUp} if the client had gone before it was made. Call it once. */
        <T> T call(Supplier<T> upstream, Supplier<T> whenGivenUp) {
            synchronized (this) {
                if (givenUp) {
                    return whenGivenUp.get();
                }
                calling = Thread.currentThread();
            }
            try {
                return upstream.get();
            } catch (RuntimeException e) {
                if (isGivenUp()) {
                    return whenGivenUp.get();
                }
                throw e;
            } finally {
                synchronized (this) {
                    calling = null;
                    // of this call only: what follows it must not be interrupted
                    Thread.interrupted();
                }
            }
        }

        synchronized boolean isGivenUp() {
            return givenUp;
        }

        private synchronized void giveUp() {
            givenUp = true;
            if (calling != null) {
                calling.interrupt();
            }
        }
    }

    /**
     * Runs {@code work} on {@code scheduler}, and releases {@code hold} at
     * its end if it has not settled it. When the client goes away the
     * upstream call is interrupted; should it not react, the hold is
     * released after a moment without it.
     */
    static <T> Mono<T> run(Scheduler scheduler, QuotaHolds.Hold hold, Function<Upstream, T> work) {
        return Mono.create(sink -> {
            Upstream upstream = new Upstream();
            sink.onCancel(() -> {
                upstream.giveUp();
                hold.releaseAfter(GRACE);
            });
            schedule(scheduler, sink, () -> {
                try {
                    return work.apply(upstream);
                } finally {
                    hold.release();
                }
            }, hold::releaseSoon);
        });
    }

    /** Runs {@code work}, none of which is given up on, on {@code scheduler}; a null result completes empty. */
    public static <T> Mono<T> run(Scheduler scheduler, Supplier<T> work) {
        return Mono.create(sink -> schedule(scheduler, sink, work, () -> { }));
    }

    private static <T> void schedule(Scheduler scheduler, MonoSink<T> sink, Supplier<T> work, Runnable notRun) {
        AtomicBoolean givenUp = new AtomicBoolean();
        sink.onDispose(() -> givenUp.set(true));
        try {
            scheduler.schedule(() -> {
                T result;
                try {
                    result = work.get();
                } catch (RuntimeException | Error e) {
                    if (givenUp.get()) {
                        log.debug("The end of a request that its client had left failed", e);
                    } else {
                        sink.error(e);
                    }
                    return;
                }
                sink.success(result);
            });
        } catch (RejectedExecutionException shuttingDown) {
            notRun.run();
            sink.error(shuttingDown);
        }
    }
}
