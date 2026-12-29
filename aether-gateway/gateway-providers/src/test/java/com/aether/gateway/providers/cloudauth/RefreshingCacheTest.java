package com.aether.gateway.providers.cloudauth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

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

    /** A source of credentials that has gone silent: every fetch waits until the test lets it go. */
    private static final class Silent implements Supplier<Expiring<String>> {
        private final AtomicInteger fetches = new AtomicInteger();
        private final CountDownLatch answered = new CountDownLatch(1);

        @Override
        public Expiring<String> get() {
            fetches.incrementAndGet();
            try {
                answered.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while fetching", e);
            }
            return new Expiring<>("value", NOW.plus(Duration.ofHours(1)));
        }
    }

    /** One caller of the cache on a thread of its own, and how its call ended. */
    private static final class Caller {
        private final AtomicReference<String> value = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final AtomicBoolean interruptedAtTheEnd = new AtomicBoolean();
        private final Thread thread;

        Caller(RefreshingCache<String> cache) {
            thread = Thread.ofVirtual().start(() -> {
                try {
                    value.set(cache.get());
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
                interruptedAtTheEnd.set(Thread.currentThread().isInterrupted());
            });
        }

        boolean endedWithin(Duration wait) throws InterruptedException {
            return thread.join(wait);
        }
    }

    private static void awaitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(what).isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    @Test
    void aCallerWaitingForAnotherCallersFetchCanBeInterruptedWhileTheSourceIsSilent() throws InterruptedException {
        Silent source = new Silent();
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        Caller fetching = new Caller(cache);
        awaitUntil("the first caller is fetching", () -> source.fetches.get() == 1);
        List<Caller> waiting = List.of(new Caller(cache), new Caller(cache), new Caller(cache));
        Thread.sleep(100);

        Caller givenUpOn = waiting.getFirst();
        givenUpOn.thread.interrupt();

        assertThat(givenUpOn.endedWithin(Duration.ofSeconds(2))).as("the interrupted caller stopped waiting").isTrue();
        assertThat(givenUpOn.failure.get()).isInstanceOf(CancellationException.class);
        assertThat(givenUpOn.interruptedAtTheEnd).as("the caller is still interrupted").isTrue();
        assertThat(fetching.endedWithin(Duration.ofMillis(50))).as("the fetch goes on for the others").isFalse();

        source.answered.countDown();

        assertThat(fetching.endedWithin(Duration.ofSeconds(2))).isTrue();
        assertThat(fetching.value).hasValue("value");
        for (Caller other : waiting.subList(1, waiting.size())) {
            assertThat(other.endedWithin(Duration.ofSeconds(2))).isTrue();
            assertThat(other.value).hasValue("value");
        }
        assertThat(source.fetches).as("one fetch served every caller that waited").hasValue(1);
    }

    @Test
    void callersGivenUpOnWhileTheSourceIsSilentAllStopAndNoneOfThemFetchesAgain() throws InterruptedException {
        Silent source = new Silent();
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        Caller fetching = new Caller(cache);
        awaitUntil("the first caller is fetching", () -> source.fetches.get() == 1);
        List<Caller> waiting = List.of(new Caller(cache), new Caller(cache), new Caller(cache), new Caller(cache));
        Thread.sleep(100);

        waiting.forEach(caller -> caller.thread.interrupt());
        fetching.thread.interrupt();

        for (Caller caller : waiting) {
            assertThat(caller.endedWithin(Duration.ofSeconds(2))).isTrue();
            assertThat(caller.failure.get()).isInstanceOf(CancellationException.class);
        }
        assertThat(fetching.endedWithin(Duration.ofSeconds(2))).isTrue();
        assertThat(source.fetches).as("a caller that was given up on does not start a fetch of its own").hasValue(1);
    }

    /** A source that answers, or fails, only once the caller asking it has been interrupted; later callers get a value at once. */
    private record InterruptedOnce(AtomicInteger fetches, Supplier<Expiring<String>> onceInterrupted) implements Supplier<Expiring<String>> {
        @Override
        public Expiring<String> get() {
            if (fetches.incrementAndGet() > 1) {
                return new Expiring<>("found", NOW.plus(Duration.ofHours(1)));
            }
            while (!Thread.currentThread().isInterrupted()) {
                Thread.onSpinWait();
            }
            return onceInterrupted.get();
        }
    }

    private static void assertAnInterruptedFetchIsNotStored(Supplier<Expiring<String>> onceInterrupted) throws InterruptedException {
        var source = new InterruptedOnce(new AtomicInteger(), onceInterrupted);
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        Caller givenUpOn = new Caller(cache);
        awaitUntil("the caller is fetching", () -> source.fetches().get() == 1);

        givenUpOn.thread.interrupt();

        assertThat(givenUpOn.endedWithin(Duration.ofSeconds(2))).isTrue();
        assertThat(givenUpOn.value).hasNullValue();
        assertThat(givenUpOn.failure.get()).isInstanceOf(CancellationException.class);
        assertThat(givenUpOn.interruptedAtTheEnd).as("the caller is still interrupted").isTrue();
        assertThat(cache.get()).isEqualTo("found");
        assertThat(source.fetches()).hasValue(2);
    }

    @Test
    void whatAnInterruptedFetchReturnedIsNotStoredAndTheNextCallerFetchesAgain() throws InterruptedException {
        assertAnInterruptedFetchIsNotStored(() -> new Expiring<>("none found", NOW.plus(Duration.ofHours(1))));
    }

    @Test
    void aFetchThatFailsBecauseItWasInterruptedEndsAsCancelledAndTheNextCallerFetchesAgain() throws InterruptedException {
        assertAnInterruptedFetchIsNotStored(() -> {
            throw new IllegalStateException("the connection was closed by the interrupt");
        });
    }

    @Test
    void anInterruptedBackgroundRefreshKeepsTheCurrentValue() {
        var clock = new MovableClock(NOW);
        var fetches = new AtomicInteger();
        var background = new ArrayList<Runnable>();
        var cache = new RefreshingCache<>(() -> new Expiring<>("value-" + fetches.incrementAndGet(), clock.instant().plus(Duration.ofHours(1))),
                clock, background::add);
        cache.get();
        clock.advance(Duration.ofMinutes(56));
        cache.get();

        Thread.currentThread().interrupt();
        try {
            background.getFirst().run();
        } finally {
            Thread.interrupted();
        }

        assertThat(cache.get()).isEqualTo("value-1");
    }

    /** A source whose first fetch ends, when the test says so, as {@code first} does; every later fetch finds a value at once. */
    private static final class HeldOnce implements Supplier<Expiring<String>> {
        private final AtomicInteger fetches = new AtomicInteger();
        private final CountDownLatch letGo = new CountDownLatch(1);
        private final RuntimeException failure;

        private HeldOnce(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public Expiring<String> get() {
            if (fetches.incrementAndGet() > 1) {
                return new Expiring<>("found", NOW.plus(Duration.ofHours(1)));
            }
            try {
                letGo.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        }
    }

    private static List<Caller> callersWaitingBehindTheFetchOf(HeldOnce source, RefreshingCache<String> cache, int count) throws InterruptedException {
        List<Caller> waiting = Stream.generate(() -> new Caller(cache)).limit(count).toList();
        awaitUntil("every other caller waits for the fetch that is under way",
                () -> waiting.stream().allMatch(caller -> caller.thread.getState() == Thread.State.WAITING));
        assertThat(source.fetches).hasValue(1);
        return waiting;
    }

    @Test
    void aFailedFetchFailsEveryCallerThatWasWaitingForItInsteadOfBeingRepeatedByEachOfThem() throws InterruptedException {
        IllegalStateException down = new IllegalStateException("token endpoint down");
        HeldOnce source = new HeldOnce(down);
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        Caller fetching = new Caller(cache);
        awaitUntil("the first caller is fetching", () -> source.fetches.get() == 1);
        List<Caller> waiting = callersWaitingBehindTheFetchOf(source, cache, 20);

        source.letGo.countDown();

        assertThat(fetching.endedWithin(Duration.ofSeconds(10))).isTrue();
        assertThat(fetching.failure.get()).isSameAs(down);
        for (Caller caller : waiting) {
            assertThat(caller.endedWithin(Duration.ofSeconds(10))).isTrue();
            assertThat(caller.failure.get()).isSameAs(down);
        }
        assertThat(source.fetches).as("one failing fetch was made for all of them").hasValue(1);
    }

    @Test
    void aCallerThatComesAfterAFailedFetchFetchesAgain() {
        HeldOnce source = new HeldOnce(new IllegalStateException("token endpoint down"));
        source.letGo.countDown();
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        assertThatThrownBy(cache::get).hasMessage("token endpoint down");

        assertThat(cache.get()).isEqualTo("found");
        assertThat(source.fetches).hasValue(2);
    }

    @Test
    void aFetchThatWasGivenUpOnIsNoFailureForTheCallersWaitingForItAndOneOfThemFetches() throws InterruptedException {
        HeldOnce source = new HeldOnce(new IllegalStateException("closed by the interrupt"));
        var cache = new RefreshingCache<>(source, new MovableClock(NOW), Runnable::run);
        Caller fetching = new Caller(cache);
        awaitUntil("the first caller is fetching", () -> source.fetches.get() == 1);
        List<Caller> waiting = callersWaitingBehindTheFetchOf(source, cache, 5);

        fetching.thread.interrupt();

        assertThat(fetching.endedWithin(Duration.ofSeconds(10))).isTrue();
        assertThat(fetching.failure.get()).isInstanceOf(CancellationException.class);
        for (Caller caller : waiting) {
            assertThat(caller.endedWithin(Duration.ofSeconds(10))).isTrue();
            assertThat(caller.value).hasValue("found");
        }
        assertThat(source.fetches).hasValue(2);
    }
}
