package com.aether.gateway.live;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The hard limit on what one run can spend: every HTTP request the suite
 * sends is admitted here first (see {@link GuardedHttp}), and the request
 * that would pass the ceiling is refused before it leaves the machine.
 */
final class SpendGuard {

    static final String SETTING = "AETHER_LIVE_MAX_REQUESTS";
    static final int DEFAULT_CEILING = 100;

    static final class CeilingReached extends RuntimeException {
        CeilingReached(int ceiling) {
            super("spend ceiling of " + ceiling + " request(s) per run reached; raise " + SETTING + " to send more");
        }
    }

    private final int ceiling;
    private final AtomicInteger sent = new AtomicInteger();
    private final AtomicBoolean tripped = new AtomicBoolean();

    SpendGuard(int ceiling) {
        if (ceiling < 1) {
            throw new IllegalArgumentException(SETTING + " must be at least 1, was " + ceiling);
        }
        this.ceiling = ceiling;
    }

    static SpendGuard fromEnv(LiveEnv env) {
        return new SpendGuard(env.get(SETTING).map(SpendGuard::parse).orElse(DEFAULT_CEILING));
    }

    private static int parse(String value) {
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(SETTING + " must be a whole number, was '" + value + "'");
        }
    }

    void admit() {
        int admitted = sent.getAndUpdate(count -> Math.min(count + 1, ceiling));
        if (admitted >= ceiling) {
            tripped.set(true);
            throw new CeilingReached(ceiling);
        }
    }

    int ceiling() {
        return ceiling;
    }

    int requestsSent() {
        return sent.get();
    }

    boolean exhausted() {
        return sent.get() >= ceiling;
    }

    boolean tripped() {
        return tripped.get();
    }

    String ceilingMessage() {
        return new CeilingReached(ceiling).getMessage();
    }
}
