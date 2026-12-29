package com.aether.gateway.providers.cloudauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public final class RefreshingCache<T> implements Supplier<T> {

    static final Duration PREFETCH = Duration.ofMinutes(5);
    static final Duration STALE = Duration.ofMinutes(1);

    private final Supplier<Expiring<T>> fetch;
    private final Clock clock;
    private final Executor executor;
    private final AtomicReference<Expiring<T>> cached = new AtomicReference<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final ReentrantLock fetching = new ReentrantLock();
    private volatile Failure latestFailure = new Failure(0, null);

    /** Written only with {@link #fetching} held; {@code number} grows by one with every fetch that fails. */
    private record Failure(long number, RuntimeException cause) {
    }

    public RefreshingCache(Supplier<Expiring<T>> fetch, Clock clock, Executor executor) {
        this.fetch = fetch;
        this.clock = clock;
        this.executor = executor;
    }

    public static <T> RefreshingCache<T> of(Supplier<Expiring<T>> fetch, Clock clock) {
        return new RefreshingCache<>(fetch, clock, Executors.newVirtualThreadPerTaskExecutor());
    }

    /** As {@link #of}, for a source that is asked only when a value is missing or about to expire, never ahead of time. */
    public static <T> RefreshingCache<T> withoutPrefetch(Supplier<Expiring<T>> fetch, Clock clock) {
        return new RefreshingCache<>(fetch, clock, prefetch -> { });
    }

    @Override
    public T get() {
        Expiring<T> current = cached.get();
        Instant now = clock.instant();
        if (current == null || !now.isBefore(minus(current.expiresAt(), STALE))) {
            return fetchNow();
        }
        if (!now.isBefore(minus(current.expiresAt(), PREFETCH)) && refreshing.compareAndSet(false, true)) {
            executor.execute(this::refreshQuietly);
        }
        return current.value();
    }

    /**
     * One caller fetches and the others wait for what comes of it: its
     * value, or its failure, which is thrown to all of them. Asking a
     * failing source again for each of them would make the last one wait
     * for every fetch before its own. Only a caller that comes after the
     * failure, and one that waited for a fetch that was given up on, asks
     * the source again.
     *
     * <p>The wait is
     * for a call over the network, so it is a wait a caller can be
     * interrupted in: a caller that is given up on while the source is
     * silent stops waiting, stays interrupted, and starts no fetch of its
     * own. (A monitor would hold it until the fetch ended, and would pin
     * a virtual thread to its carrier on Java 21 to 23.)
     */
    private T fetchNow() {
        long failuresBefore = latestFailure.number();
        try {
            fetching.lockInterruptibly();
        } catch (InterruptedException givenUpOn) {
            Thread.currentThread().interrupt();
            throw new CancellationException("interrupted while waiting for credentials to be fetched");
        }
        try {
            Expiring<T> current = cached.get();
            if (current != null && clock.instant().isBefore(minus(current.expiresAt(), STALE))) {
                return current.value();
            }
            Failure latest = latestFailure;
            if (latest.number() > failuresBefore) {
                throw latest.cause();
            }
            Expiring<T> fresh = fetchForEveryoneWaiting();
            cached.set(fresh);
            return fresh.value();
        } finally {
            fetching.unlock();
        }
    }

    private Expiring<T> fetchForEveryoneWaiting() {
        try {
            return fetchUnlessInterrupted();
        } catch (CancellationException givenUpOn) {
            throw givenUpOn;
        } catch (RuntimeException failure) {
            latestFailure = new Failure(latestFailure.number() + 1, failure);
            throw failure;
        }
    }

    /**
     * What a fetch came back with once its thread has been interrupted
     * says nothing about the source: the interrupt closes the connection,
     * which a source may read as "nothing there". It is never stored, and
     * the call ends as cancelled with the thread still interrupted.
     */
    private Expiring<T> fetchUnlessInterrupted() {
        Expiring<T> fresh;
        try {
            fresh = fetch.get();
        } catch (RuntimeException failure) {
            throw Thread.currentThread().isInterrupted() ? interruptedWhileFetching(failure) : failure;
        }
        if (Thread.currentThread().isInterrupted()) {
            throw interruptedWhileFetching(null);
        }
        return fresh;
    }

    private static CancellationException interruptedWhileFetching(RuntimeException failure) {
        var cancelled = new CancellationException("interrupted while credentials were being fetched");
        cancelled.initCause(failure);
        return cancelled;
    }

    private void refreshQuietly() {
        try {
            cached.set(fetchUnlessInterrupted());
        } catch (RuntimeException keepCurrentValue) {
        } finally {
            refreshing.set(false);
        }
    }

    private static Instant minus(Instant instant, Duration duration) {
        return instant.equals(Instant.MAX) ? Instant.MAX : instant.minus(duration);
    }
}
