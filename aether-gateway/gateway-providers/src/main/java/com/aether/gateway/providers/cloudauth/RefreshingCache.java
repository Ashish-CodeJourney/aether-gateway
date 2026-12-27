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

    public RefreshingCache(Supplier<Expiring<T>> fetch, Clock clock, Executor executor) {
        this.fetch = fetch;
        this.clock = clock;
        this.executor = executor;
    }

    public static <T> RefreshingCache<T> of(Supplier<Expiring<T>> fetch, Clock clock) {
        return new RefreshingCache<>(fetch, clock, Executors.newVirtualThreadPerTaskExecutor());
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
     * One caller fetches and the others wait for its value. The wait is
     * for a call over the network, so it is a wait a caller can be
     * interrupted in: a caller that is given up on while the source is
     * silent stops waiting, stays interrupted, and starts no fetch of its
     * own. (A monitor would hold it until the fetch ended, and would pin
     * a virtual thread to its carrier on Java 21 to 23.)
     */
    private T fetchNow() {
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
            Expiring<T> fresh = fetchUnlessInterrupted();
            cached.set(fresh);
            return fresh.value();
        } finally {
            fetching.unlock();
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
