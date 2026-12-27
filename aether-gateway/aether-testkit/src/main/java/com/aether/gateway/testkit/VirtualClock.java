package com.aether.gateway.testkit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A clock that only moves when told to. Simulated latency, slow streams
 * and timeouts advance it instead of sleeping, so a test that "waits"
 * thirty seconds finishes in microseconds and always takes the same time.
 * It starts at 2026-01-01T00:00:00Z unless given another instant.
 */
public final class VirtualClock extends Clock {

    private static final Instant DEFAULT_START = Instant.parse("2026-01-01T00:00:00Z");

    private final Instant start;
    private final AtomicLong elapsedNanos = new AtomicLong();

    public VirtualClock() {
        this(DEFAULT_START);
    }

    public VirtualClock(Instant start) {
        this.start = Objects.requireNonNull(start, "start");
    }

    /** Moves the clock forward. A negative duration is rejected: time never goes back. */
    public void advance(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("a clock cannot go back: " + duration);
        }
        elapsedNanos.addAndGet(duration.toNanos());
    }

    /** How far the clock has been advanced since it was created. */
    public Duration elapsed() {
        return Duration.ofNanos(elapsedNanos.get());
    }

    /** A monotonic reading in nanoseconds, the virtual counterpart of {@link System#nanoTime()}. */
    public long nanoTime() {
        return elapsedNanos.get();
    }

    @Override
    public Instant instant() {
        return start.plusNanos(elapsedNanos.get());
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        VirtualClock source = this;
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return zone;
            }

            @Override
            public Clock withZone(ZoneId other) {
                return source.withZone(other);
            }

            @Override
            public Instant instant() {
                return source.instant();
            }
        };
    }
}
