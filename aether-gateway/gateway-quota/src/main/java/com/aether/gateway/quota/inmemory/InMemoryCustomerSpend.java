package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.CustomerSpendPort;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-customer monthly spend held in process memory (lite mode
 * and tests). Every operation runs under one lock, so reserve is atomic.
 * Spend resets on restart and at the start of each UTC month. What a
 * request holds of the budget is dropped one lease (five minutes unless
 * set) after it was reserved or last renewed, should it never be released.
 */
public class InMemoryCustomerSpend implements CustomerSpendPort {

    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(5);

    private record Hold(String counter, BigDecimal amount, Instant deadline) {
        Hold until(Instant newDeadline) {
            return new Hold(counter, amount, newDeadline);
        }
    }

    private final Clock clock;
    private final Duration lease;
    private final Map<String, BigDecimal> spentByCounter = new HashMap<>();
    private final Map<String, Hold> holds = new HashMap<>();

    public InMemoryCustomerSpend() {
        this(Clock.systemUTC());
    }

    public InMemoryCustomerSpend(Clock clock) {
        this(clock, DEFAULT_LEASE);
    }

    /** {@code lease}: how long a request's share of the budget is held unless it is renewed or released. */
    public InMemoryCustomerSpend(Clock clock, Duration lease) {
        this.clock = clock;
        this.lease = lease;
    }

    @Override
    public synchronized boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
        Instant now = clock.instant();
        holds.values().removeIf(hold -> !hold.deadline().isAfter(now));
        String counter = counter(keyId, customerId);
        BigDecimal spent = spentByCounter.getOrDefault(counter, BigDecimal.ZERO);
        BigDecimal held = holds.entrySet().stream()
                .filter(hold -> hold.getValue().counter().equals(counter) && !hold.getKey().equals(requestId))
                .map(hold -> hold.getValue().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (spent.compareTo(limitUsd) >= 0 || spent.add(held).add(estimateUsd).compareTo(limitUsd) > 0) {
            return false;
        }
        holds.put(requestId, new Hold(counter, estimateUsd, now.plus(lease)));
        return true;
    }

    @Override
    public synchronized void release(String requestId) {
        holds.remove(requestId);
    }

    @Override
    public synchronized void renew(String requestId) {
        holds.computeIfPresent(requestId, (id, hold) -> hold.until(clock.instant().plus(lease)));
    }

    @Override
    public synchronized void charge(String keyId, String customerId, BigDecimal costUsd) {
        spentByCounter.merge(counter(keyId, customerId), costUsd, BigDecimal::add);
    }

    @Override
    public synchronized BigDecimal spentThisMonth(String keyId, String customerId) {
        return spentByCounter.getOrDefault(counter(keyId, customerId), BigDecimal.ZERO);
    }

    private String counter(String keyId, String customerId) {
        return keyId + "|" + customerId + "|" + YearMonth.now(clock);
    }
}
