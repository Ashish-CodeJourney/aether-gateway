package com.aether.gateway.quota.internal;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Says what could not be given back: the first failure at once, those that
 * follow within an interval in one line at its end, so that an outage that
 * thousands of requests run into does not fill the log.
 */
public final class SettleFailureLog {

    private static final String CONSEQUENCE =
            "A concurrency slot is held until its deadline; tokens stay counted against the key's month";

    private final Consumer<String> lines;
    private final Duration interval;
    private final Map<String, Long> notYetLogged = new TreeMap<>();
    private Throwable last;
    private boolean intervalRunning;

    public SettleFailureLog(Consumer<String> lines, Duration interval) {
        this.lines = lines;
        this.interval = interval;
    }

    public synchronized void failed(String what, String keyId, String requestId, Throwable why) {
        if (intervalRunning) {
            notYetLogged.merge(what, 1L, Long::sum);
            last = why;
            return;
        }
        lines.accept("Could not settle the " + what + " that request " + requestId + " of key " + keyId + " had reserved: " + why
                + ". " + CONSEQUENCE);
        startInterval();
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
        String failures = notYetLogged.entrySet().stream()
                .map(failed -> failed.getValue() + " " + failed.getKey())
                .collect(Collectors.joining(", "));
        lines.accept("Could not settle what more requests had reserved, in the last " + interval.toSeconds() + " seconds: "
                + failures + ". The last failure: " + last + ". " + CONSEQUENCE);
        notYetLogged.clear();
        startInterval();
    }
}
