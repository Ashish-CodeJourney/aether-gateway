package com.aether.gateway.observability;

import java.time.Duration;
import java.util.function.LongConsumer;

/** Adds up what there is to warn of and says so at once the first time, then at most once per interval. */
final class OccasionalWarning {

    private final long interval;
    private long unsaid;
    private boolean saidBefore;
    private long saidAt;

    OccasionalWarning(Duration interval) {
        this.interval = interval.toNanos();
    }

    /** Hands {@code warn} how many there were since it last ran, if it may run again. */
    void count(long more, LongConsumer warn) {
        say(take(more, false), warn);
    }

    /** {@link #count} for the last time, whenever {@code warn} last ran. */
    void sayWhatIsLeft(LongConsumer warn) {
        say(take(0, true), warn);
    }

    private static void say(long due, LongConsumer warn) {
        if (due > 0) {
            warn.accept(due);
        }
    }

    private synchronized long take(long more, boolean atOnce) {
        unsaid += more;
        long now = System.nanoTime();
        if (unsaid == 0 || (!atOnce && saidBefore && now - saidAt < interval)) {
            return 0;
        }
        long due = unsaid;
        unsaid = 0;
        saidBefore = true;
        saidAt = now;
        return due;
    }
}
