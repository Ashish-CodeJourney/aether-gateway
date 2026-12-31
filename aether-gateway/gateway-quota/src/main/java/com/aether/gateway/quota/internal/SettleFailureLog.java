package com.aether.gateway.quota.internal;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Says what could not be given back: the first failure at once, those that
 * follow within an interval in one line at its end, so that an outage that
 * thousands of requests run into does not fill the log.
 */
public final class SettleFailureLog {

    private static final Duration INTERVAL = Duration.ofSeconds(10);
    private static final int MOST_CAUSES = 5;

    private final Consumer<String> lines;
    private final Duration interval;
    private final Map<String, Long> notYetLogged = new TreeMap<>();
    private String last;
    private boolean intervalRunning;

    public SettleFailureLog(Consumer<String> lines) {
        this(lines, INTERVAL);
    }

    SettleFailureLog(Consumer<String> lines, Duration interval) {
        this.lines = lines;
        this.interval = interval;
    }

    public void failed(String what, String keyId, String requestId, Throwable why) {
        log(what, "Could not settle the " + what + " that request " + requestId + " of key " + keyId + " had reserved: " + causesOf(why)
                + ". A concurrency slot and a customer's budget are held until their deadline; tokens stay counted against the key's month");
    }

    /** {@code kind} is what the summary counts; {@code line} is logged at once, or if it is the last of an interval. */
    public synchronized void log(String kind, String line) {
        if (intervalRunning) {
            notYetLogged.merge(kind, 1L, Long::sum);
            last = line;
            return;
        }
        lines.accept(line);
        startInterval();
    }

    /**
     * The exception and what caused it, on one line. The outermost often
     * says only that a store could not be reached, the next one where, and
     * the last one why.
     */
    public static String causesOf(Throwable failure) {
        return Stream.iterate(failure, cause -> cause != null, Throwable::getCause)
                .limit(MOST_CAUSES)
                .map(cause -> cause.toString().replaceAll("\\s+", " "))
                .collect(Collectors.joining(", caused by "));
    }

    private void startInterval() {
        intervalRunning = true;
        Thread.ofVirtual().name("aether-quota-failure-log").start(() -> {
            try {
                Thread.sleep(interval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            intervalOver();
        });
    }

    private synchronized void intervalOver() {
        intervalRunning = false;
        if (notYetLogged.isEmpty()) {
            return;
        }
        String counts = notYetLogged.entrySet().stream()
                .map(counted -> counted.getValue() + " " + counted.getKey())
                .collect(Collectors.joining(", "));
        lines.accept("Also in the last " + interval.toSeconds() + " seconds: " + counts + ". The last: " + last);
        notYetLogged.clear();
        startInterval();
    }
}
