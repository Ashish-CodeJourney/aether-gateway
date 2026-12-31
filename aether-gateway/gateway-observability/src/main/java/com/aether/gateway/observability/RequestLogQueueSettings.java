package com.aether.gateway.observability;

import java.time.Duration;

/**
 * How a {@link QueuedRequestLog} holds and writes rows.
 *
 * @param capacity      most rows held in memory, waiting or being written; a row that finds it full is dropped
 * @param batchSize     most rows written in one transaction
 * @param flushInterval longest a row waits for others to be written with, zero to write at once
 * @param shutdownWait  longest a shutdown waits for the rows still held; more than a day counts as a day
 */
public record RequestLogQueueSettings(int capacity, int batchSize, Duration flushInterval, Duration shutdownWait) {

    private static final int LARGEST_CAPACITY = 10_000_000;
    /** A row has 32 parameters, and Postgres takes 65,535 in a statement. */
    private static final int LARGEST_BATCH = 2_000;
    private static final Duration LONGEST_SHUTDOWN = Duration.ofDays(1);

    public static final RequestLogQueueSettings DEFAULTS =
            new RequestLogQueueSettings(50_000, 500, Duration.ofMillis(100), Duration.ofSeconds(5));

    public RequestLogQueueSettings {
        check("queue-capacity", "from 1 to " + LARGEST_CAPACITY, capacity >= 1 && capacity <= LARGEST_CAPACITY, capacity);
        check("batch-size", "from 1 to " + LARGEST_BATCH, batchSize >= 1 && batchSize <= LARGEST_BATCH, batchSize);
        check("flush-interval", "from 0s to 1m",
                !flushInterval.isNegative() && flushInterval.compareTo(Duration.ofMinutes(1)) <= 0, flushInterval);
        check("shutdown-wait", "longer than zero", shutdownWait.isPositive(), shutdownWait);
        shutdownWait = shutdownWait.compareTo(LONGEST_SHUTDOWN) > 0 ? LONGEST_SHUTDOWN : shutdownWait;
    }

    private static void check(String setting, String allowed, boolean valid, Object value) {
        if (!valid) {
            throw new IllegalArgumentException("aether.request-log." + setting + " must be " + allowed + ", was " + value);
        }
    }
}
