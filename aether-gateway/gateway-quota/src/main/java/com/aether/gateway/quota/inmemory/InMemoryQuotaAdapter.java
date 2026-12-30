package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.SoftLimitCalculator;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.inmemory.Reservations.Reservation;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lite mode: quota enforcement for a single process. Each
 * key's RPS bucket, concurrency slots and monthly budget live in one
 * {@link KeyState}, changed atomically per key by
 * {@link ConcurrentHashMap#compute}, so the RPS, concurrency and budget
 * checks happen as one step and a rejection never leaves anything
 * partially acquired. There is no store to lose, so unlike the Redis
 * adapter there is no fail-closed path. Limits are per process: N
 * replicas would enforce N times every limit.
 *
 * <p>Keeps the promises the Redis store makes: a request is charged its
 * usage however long it took, to the UTC month in which it reserved its
 * tokens; a reservation that is never settled stays charged; and a
 * concurrency slot that is neither released nor renewed frees itself one
 * lease (five minutes unless set) after it was taken or last renewed. The
 * budget counter starts afresh each UTC month. A call costs the same
 * however many requests of its key are in flight.
 */
public class InMemoryQuotaAdapter implements QuotaPort {

    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(5);

    /** {@code slots} is the one part that changes in place, and only while its key is being computed. */
    private record KeyState(TokenBucket bucket, Slots slots, YearMonth month, long usedThisMonth) {

        static KeyState empty(Instant now) {
            return new KeyState(null, new Slots(), monthOf(now), 0);
        }

        KeyState at(Instant now) {
            slots.freeExpiredAt(now);
            YearMonth currentMonth = monthOf(now);
            return currentMonth.equals(month) ? this : new KeyState(bucket, slots, currentMonth, 0);
        }

        KeyState withBucket(TokenBucket newBucket) {
            return new KeyState(newBucket, slots, month, usedThisMonth);
        }

        KeyState using(long tokens) {
            return new KeyState(bucket, slots, month, usedThisMonth + tokens);
        }

        KeyState settling(Reservation reservation, long actualTokens) {
            return reservation.month().equals(month) ? using(actualTokens - reservation.tokens()) : this;
        }

        long remaining(Long budget) {
            return budget == null ? 0 : Math.max(0, budget - usedThisMonth);
        }
    }

    private record Transition(KeyState state, QuotaDecision decision) {
    }

    private final InstantSource clock;
    private final Duration lease;
    private final Map<String, KeyState> states = new ConcurrentHashMap<>();
    private final Reservations reservations = new Reservations();

    public InMemoryQuotaAdapter(InstantSource clock) {
        this(clock, DEFAULT_LEASE);
    }

    /** {@code lease}: how long a concurrency slot is held unless it is renewed or released. */
    public InMemoryQuotaAdapter(InstantSource clock, Duration lease) {
        this.clock = clock;
        this.lease = lease;
    }

    @Override
    public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
        Instant now = clock.instant();
        AtomicReference<QuotaDecision> decision = new AtomicReference<>();
        states.compute(key.keyId(), (ignored, current) -> {
            Transition transition = admit(stateOrEmpty(current, now), key, requestId, estimatedTokens, now);
            decision.set(transition.decision());
            return transition.state();
        });
        return decision.get();
    }

    private Transition admit(KeyState state, ApiKeyContext key, String requestId, long estimatedTokens, Instant now) {
        Long budget = key.monthlyTokenBudget();
        KeyState afterRps = state;
        if (key.rpsLimit() != null) {
            TokenBucket bucket = (state.bucket() == null ? TokenBucket.full(key.rpsLimit(), now) : state.bucket())
                    .refilled(key.rpsLimit(), now);
            if (!bucket.hasToken()) {
                return new Transition(state.withBucket(bucket), new QuotaDecision.Rejected("rps_exceeded", state.remaining(budget)));
            }
            afterRps = state.withBucket(bucket.withOneTokenTaken());
        }

        if (key.concurrencyLimit() != null && !afterRps.slots().admits(requestId, key.concurrencyLimit())) {
            return new Transition(afterRps, new QuotaDecision.Rejected("concurrency_exceeded", afterRps.remaining(budget)));
        }

        if (budget != null && afterRps.usedThisMonth() + estimatedTokens > budget) {
            return new Transition(afterRps, new QuotaDecision.Rejected("budget_exceeded", afterRps.remaining(budget)));
        }

        if (key.concurrencyLimit() != null) {
            afterRps.slots().holdUntil(requestId, now.plus(lease));
        }
        long reservedTokens = budget == null ? 0 : estimatedTokens;
        reservations.add(key.keyId(), requestId, new Reservation(reservedTokens, afterRps.month(), now));
        if (budget == null) {
            return new Transition(afterRps, new QuotaDecision.Allowed(requestId, Long.MAX_VALUE, false));
        }

        KeyState reserved = afterRps.using(reservedTokens);
        long remaining = reserved.remaining(budget);
        return new Transition(reserved,
                new QuotaDecision.Allowed(requestId, remaining, SoftLimitCalculator.isNearMonthlyLimit(remaining, budget)));
    }

    @Override
    public void reconcile(String keyId, String requestId, long actualTokens) {
        Instant now = clock.instant();
        Optional<Reservation> reservation = reservations.take(keyId, requestId);
        states.compute(keyId, (ignored, current) -> {
            KeyState state = stateOrEmpty(current, now);
            return reservation.map(reserved -> state.settling(reserved, actualTokens))
                    .orElseGet(() -> state.using(actualTokens));
        });
    }

    /**
     * For a store that keeps the tokens itself: forgets an admitted request
     * without charging anything. Returns the UTC month in which it was
     * admitted, empty if it is not known or was forgotten or reconciled.
     */
    public Optional<YearMonth> forget(String keyId, String requestId) {
        return reservations.take(keyId, requestId).map(Reservation::month);
    }

    @Override
    public void releaseConcurrencySlot(String keyId, String requestId) {
        states.computeIfPresent(keyId, (ignored, current) -> {
            current.slots().free(requestId);
            return current;
        });
    }

    @Override
    public void renewConcurrencySlot(String keyId, String requestId) {
        Instant deadline = clock.instant().plus(lease);
        states.computeIfPresent(keyId, (ignored, current) -> {
            current.slots().renewUntil(requestId, deadline);
            return current;
        });
    }

    private static KeyState stateOrEmpty(KeyState current, Instant now) {
        return current == null ? KeyState.empty(now) : current.at(now);
    }

    private static YearMonth monthOf(Instant instant) {
        return YearMonth.from(instant.atZone(ZoneOffset.UTC));
    }
}
