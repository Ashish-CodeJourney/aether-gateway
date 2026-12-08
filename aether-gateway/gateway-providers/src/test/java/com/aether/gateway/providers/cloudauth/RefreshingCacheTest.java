package com.aether.gateway.providers.cloudauth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefreshingCacheTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private record Fixture(RefreshingCache<String> cache, MovableClock clock, AtomicInteger fetches, List<Runnable> background) {
    }

    private static Fixture fixture(Duration lifetime) {
        var clock = new MovableClock(NOW);
        var fetches = new AtomicInteger();
        var background = new ArrayList<Runnable>();
        Supplier<Expiring<String>> fetch = () -> {
            int n = fetches.incrementAndGet();
            return new Expiring<>("value-" + n, clock.instant().plus(lifetime));
        };
        return new Fixture(new RefreshingCache<>(fetch, clock, background::add), clock, fetches, background);
    }

    @Test
    void fetchesOnceAndServesTheCachedValueWhileItIsFresh() {
        var f = fixture(Duration.ofHours(1));

        assertThat(f.cache().get()).isEqualTo("value-1");
        f.clock().advance(Duration.ofMinutes(30));

        assertThat(f.cache().get()).isEqualTo("value-1");
        assertThat(f.fetches()).hasValue(1);
        assertThat(f.background()).isEmpty();
    }

    @Test
    void refreshesInTheBackgroundShortlyBeforeExpiryWhileStillServingTheCurrentValue() {
        var f = fixture(Duration.ofHours(1));
        f.cache().get();
        f.clock().advance(Duration.ofMinutes(56));

        assertThat(f.cache().get()).isEqualTo("value-1");
        assertThat(f.cache().get()).isEqualTo("value-1");
        assertThat(f.background()).hasSize(1);

        f.background().getFirst().run();

        assertThat(f.cache().get()).isEqualTo("value-2");
        assertThat(f.fetches()).hasValue(2);
    }

    @Test
    void refreshesSynchronouslyOnceTheValueIsAboutToExpire() {
        var f = fixture(Duration.ofHours(1));
        f.cache().get();
        f.clock().advance(Duration.ofMinutes(59).plusSeconds(30));

        assertThat(f.cache().get()).isEqualTo("value-2");
        assertThat(f.background()).isEmpty();
    }

    @Test
    void neverRefreshesAValueThatDoesNotExpire() {
        var clock = new MovableClock(NOW);
        var fetches = new AtomicInteger();
        var cache = new RefreshingCache<>(() -> {
            fetches.incrementAndGet();
            return Expiring.never("static");
        }, clock, Runnable::run);
        cache.get();
        clock.advance(Duration.ofDays(3650));

        assertThat(cache.get()).isEqualTo("static");
        assertThat(fetches).hasValue(1);
    }

    @Test
    void aFailedBackgroundRefreshKeepsTheCurrentValueAndAllowsAnotherAttempt() {
        var clock = new MovableClock(NOW);
        var calls = new AtomicInteger();
        var background = new ArrayList<Runnable>();
        var cache = new RefreshingCache<>(() -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("metadata down");
            }
            return new Expiring<>("value-" + calls.get(), clock.instant().plus(Duration.ofHours(1)));
        }, clock, background::add);
        cache.get();
        clock.advance(Duration.ofMinutes(56));
        cache.get();

        background.getFirst().run();

        assertThat(cache.get()).isEqualTo("value-1");
        assertThat(background).hasSize(2);
    }

    @Test
    void propagatesAFailedFirstFetch() {
        var cache = new RefreshingCache<String>(() -> {
            throw new IllegalStateException("no credentials");
        }, new MovableClock(NOW), Runnable::run);

        assertThatThrownBy(cache::get).hasMessage("no credentials");
    }
}
