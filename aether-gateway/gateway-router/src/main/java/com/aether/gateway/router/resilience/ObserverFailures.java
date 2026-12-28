package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ProviderAttempt;

import java.time.Duration;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * Logs the failures of one observer without filling the log: the first
 * with its stack trace, and after that at most one short line a minute
 * that says how many there were since the line before.
 */
final class ObserverFailures {

    private static final long BETWEEN_LINES = Duration.ofMinutes(1).toNanos();

    private final String observer;
    private final BiConsumer<String, Throwable> warn;
    private final LongSupplier nanoTime;
    private boolean failedBefore;
    private long lastLineAt;
    private long sinceLastLine;

    ObserverFailures(String observer, BiConsumer<String, Throwable> warn, LongSupplier nanoTime) {
        this.observer = observer;
        this.warn = warn;
        this.nanoTime = nanoTime;
    }

    synchronized void failed(ProviderAttempt attempt, RuntimeException failure) {
        long now = nanoTime.getAsLong();
        if (!failedBefore) {
            failedBefore = true;
            lastLineAt = now;
            warn.accept("The attempt observer " + observer + " failed on attempt " + attempt.number() + " at provider '" + attempt.provider()
                    + "'; the request is not affected. Further failures are counted, at most once a minute", failure);
            return;
        }
        sinceLastLine++;
        if (now - lastLineAt < BETWEEN_LINES) {
            return;
        }
        warn.accept("The attempt observer " + observer + " failed " + sinceLastLine + " more times, the last time with " + failure, null);
        lastLineAt = now;
        sinceLastLine = 0;
    }
}
