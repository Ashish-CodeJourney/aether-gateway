package com.aether.gateway.router.resilience;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * A nanosecond clock that is moved by hand, for tests that simulate slow
 * providers without sleeping, such as the TestKit's. It is read like
 * {@link System#nanoTime()}. Where a router on the wall clock would wait
 * before asking a provider again, one on simulated time calls
 * {@link #pass} and carries on.
 */
public interface SimulatedTime extends LongSupplier {

    /** Moves the clock forward by {@code duration}, which is not negative. */
    void pass(Duration duration);
}
