package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.CustomerSpendPort;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

/**
 * Issue #109: per-customer monthly spend held in process memory (lite mode
 * and tests). Every operation runs under one lock, so reserve is atomic.
 * Spend resets on restart and at the start of each UTC month.
 */
public class InMemoryCustomerSpend implements CustomerSpendPort {

    private record Totals(BigDecimal spent, BigDecimal reserved) {
        static final Totals ZERO = new Totals(BigDecimal.ZERO, BigDecimal.ZERO);

        Totals plusReserved(BigDecimal amount) {
            return new Totals(spent, reserved.add(amount));
        }

        Totals plusSpent(BigDecimal amount) {
            return new Totals(spent.add(amount), reserved);
        }
    }

    private record Reservation(String counter, BigDecimal amount) {
    }

    private final Clock clock;
    private final Map<String, Totals> totalsByCounter = new HashMap<>();
    private final Map<String, Reservation> reservations = new HashMap<>();

    public InMemoryCustomerSpend() {
        this(Clock.systemUTC());
    }

    public InMemoryCustomerSpend(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
        String counter = counter(keyId, customerId);
        Totals totals = totalsByCounter.getOrDefault(counter, Totals.ZERO);
        if (totals.spent().compareTo(limitUsd) >= 0
                || totals.spent().add(totals.reserved()).add(estimateUsd).compareTo(limitUsd) > 0) {
            return false;
        }
        totalsByCounter.put(counter, totals.plusReserved(estimateUsd));
        reservations.put(requestId, new Reservation(counter, estimateUsd));
        return true;
    }

    @Override
    public synchronized void release(String requestId) {
        Reservation reservation = reservations.remove(requestId);
        if (reservation == null) {
            return;
        }
        totalsByCounter.computeIfPresent(reservation.counter(), (counter, totals) -> totals.plusReserved(reservation.amount().negate()));
    }

    @Override
    public synchronized void charge(String keyId, String customerId, BigDecimal costUsd) {
        totalsByCounter.merge(counter(keyId, customerId), Totals.ZERO.plusSpent(costUsd), (current, added) -> current.plusSpent(costUsd));
    }

    @Override
    public synchronized BigDecimal spentThisMonth(String keyId, String customerId) {
        return totalsByCounter.getOrDefault(counter(keyId, customerId), Totals.ZERO).spent();
    }

    private String counter(String keyId, String customerId) {
        return keyId + "|" + customerId + "|" + YearMonth.now(clock);
    }
}
