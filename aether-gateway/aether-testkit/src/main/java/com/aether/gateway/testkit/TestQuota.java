package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.QuotaPort;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A small in-memory {@link QuotaPort} for tests. {@link #enforcingBudgets()}
 * keeps each key's monthly token budget the way the gateway does: a call
 * is admitted while the tokens used so far plus its estimate fit the
 * budget, the estimate is reserved, and the actual usage replaces it once
 * known. {@link #rejecting(String)} turns every call away. It does not
 * model requests per second, concurrency limits or month boundaries; plug
 * in the gateway's own in-memory adapter for those.
 */
public final class TestQuota implements QuotaPort {

    private record Ledger(long used, Map<String, Long> reservations) {
        static final Ledger EMPTY = new Ledger(0, Map.of());

        Ledger reserve(String requestId, long tokens) {
            Map<String, Long> updated = new java.util.HashMap<>(reservations);
            updated.put(requestId, tokens);
            return new Ledger(used + tokens, Map.copyOf(updated));
        }

        Ledger settle(String requestId, long actualTokens) {
            Map<String, Long> updated = new java.util.HashMap<>(reservations);
            long reserved = Optional.ofNullable(updated.remove(requestId)).orElse(0L);
            return new Ledger(used - reserved + actualTokens, Map.copyOf(updated));
        }
    }

    private final Optional<String> alwaysRejectWith;
    private final Map<String, Ledger> ledgers = new ConcurrentHashMap<>();

    private TestQuota(Optional<String> alwaysRejectWith) {
        this.alwaysRejectWith = alwaysRejectWith;
    }

    /** Enforces each key's {@code monthlyTokenBudget}; a key without one is unlimited. */
    public static TestQuota enforcingBudgets() {
        return new TestQuota(Optional.empty());
    }

    /** Rejects every call with this reason, for example {@code budget_exceeded} or {@code rps_exceeded}. */
    public static TestQuota rejecting(String reason) {
        return new TestQuota(Optional.of(reason));
    }

    /** Tokens charged to this key so far, reservations of calls still in flight included. */
    public long usedTokens(String keyId) {
        return ledgers.getOrDefault(keyId, Ledger.EMPTY).used();
    }

    @Override
    public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
        if (alwaysRejectWith.isPresent()) {
            return new QuotaDecision.Rejected(alwaysRejectWith.get(), 0);
        }
        Long budget = key.monthlyTokenBudget();
        if (budget == null) {
            return new QuotaDecision.Allowed(requestId, Long.MAX_VALUE, false);
        }
        AtomicReference<QuotaDecision> decision = new AtomicReference<>();
        ledgers.compute(key.keyId(), (keyId, current) -> {
            Ledger ledger = current == null ? Ledger.EMPTY : current;
            if (ledger.used() + estimatedTokens > budget) {
                decision.set(new QuotaDecision.Rejected("budget_exceeded", Math.max(0, budget - ledger.used())));
                return ledger;
            }
            Ledger reserved = ledger.reserve(requestId, estimatedTokens);
            decision.set(new QuotaDecision.Allowed(requestId, Math.max(0, budget - reserved.used()), false));
            return reserved;
        });
        return decision.get();
    }

    @Override
    public void reconcile(String keyId, String requestId, long actualTokens) {
        ledgers.computeIfPresent(keyId, (key, ledger) -> ledger.settle(requestId, actualTokens));
    }

    @Override
    public void releaseConcurrencySlot(String keyId, String requestId) {
    }
}
