package com.aether.gateway.providers.cloudauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class RefreshingCache<T> implements Supplier<T> {

    static final Duration PREFETCH = Duration.ofMinutes(5);
    static final Duration STALE = Duration.ofMinutes(1);

    private final Supplier<Expiring<T>> fetch;
    private final Clock clock;
    private final Executor executor;
    private final AtomicReference<Expiring<T>> cached = new AtomicReference<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();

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

    private synchronized T fetchNow() {
        Expiring<T> current = cached.get();
        if (current != null && clock.instant().isBefore(minus(current.expiresAt(), STALE))) {
            return current.value();
        }
        Expiring<T> fresh = fetch.get();
        cached.set(fresh);
        return fresh.value();
    }

    private void refreshQuietly() {
        try {
            cached.set(fetch.get());
        } catch (RuntimeException keepCurrentValue) {
        } finally {
            refreshing.set(false);
        }
    }

    private static Instant minus(Instant instant, Duration duration) {
        return instant.equals(Instant.MAX) ? Instant.MAX : instant.minus(duration);
    }
}
