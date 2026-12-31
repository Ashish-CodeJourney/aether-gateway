package com.aether.gateway.quota.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What every request in flight reserved, and in which UTC month. Adding and
 * taking one costs the same however many there are. One that is never taken
 * is dropped after 40 days, longer than any request, by a look through all
 * of them once a day.
 */
final class Reservations {

    private static final Duration KEPT = Duration.ofDays(40);
    private static final Duration BETWEEN_SWEEPS = Duration.ofDays(1);

    record Reservation(long tokens, YearMonth month, Instant madeAt) {
    }

    private record Request(String keyId, String requestId) {
    }

    private final Map<Request, Reservation> byRequest = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> lastSweep = new AtomicReference<>(Instant.EPOCH);

    void add(String keyId, String requestId, Reservation reservation) {
        sweep(reservation.madeAt());
        byRequest.put(new Request(keyId, requestId), reservation);
    }

    Optional<Reservation> take(String keyId, String requestId) {
        return Optional.ofNullable(byRequest.remove(new Request(keyId, requestId)));
    }

    private void sweep(Instant now) {
        Instant last = lastSweep.get();
        if (now.isBefore(last.plus(BETWEEN_SWEEPS)) || !lastSweep.compareAndSet(last, now)) {
            return;
        }
        byRequest.values().removeIf(reservation -> !reservation.madeAt().plus(KEPT).isAfter(now));
    }
}
