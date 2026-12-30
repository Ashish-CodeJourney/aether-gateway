package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.SoftLimitCalculator;
import com.aether.gateway.core.port.QuotaPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

import java.util.Collection;
import java.util.function.Consumer;

/**
 * Combines the RPS token bucket, concurrency cap, and monthly budget
 * reservation into one {@link QuotaPort}. Each concern's own Lua script
 * is independently atomic; this class sequences
 * them (RPS, then concurrency, then budget) and rolls back any earlier
 * acquisition if a later check rejects, so no state is left reserved on
 * a net rejection.
 *
 * <p>If Redis is unavailable, every check fails closed (reject
 * the request) rather than allowing it through unmetered. Redis may have
 * reserved something before its answer was lost, so what the rejected
 * request could hold is given back in the background.
 */
public class RedisQuotaAdapter implements QuotaPort {

    private static final Logger log = LoggerFactory.getLogger(RedisQuotaAdapter.class);

    private final RedisTokenBucket tokenBucket;
    private final RedisConcurrencyCap concurrencyCap;
    private final RedisMonthlyBudget monthlyBudget;
    private final Consumer<String> onSettleFailure;
    private final GiveBackLater later = new GiveBackLater();

    public RedisQuotaAdapter(RedisTokenBucket tokenBucket, RedisConcurrencyCap concurrencyCap, RedisMonthlyBudget monthlyBudget) {
        this(tokenBucket, concurrencyCap, monthlyBudget, what -> { });
    }

    /**
     * As the constructor above, telling {@code onSettleFailure} each time
     * something a request had reserved could not be given back because
     * Redis was unavailable: {@code tokens} or {@code concurrency_slot}.
     */
    public RedisQuotaAdapter(RedisTokenBucket tokenBucket, RedisConcurrencyCap concurrencyCap, RedisMonthlyBudget monthlyBudget,
                             Consumer<String> onSettleFailure) {
        this.onSettleFailure = onSettleFailure;
        this.tokenBucket = tokenBucket;
        this.concurrencyCap = concurrencyCap;
        this.monthlyBudget = monthlyBudget;
    }

    @Override
    public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
        boolean slotMayBeTaken = false;
        boolean tokensMayBeTaken = false;
        try {
            if (key.rpsLimit() != null && !tokenBucket.tryConsume(key.keyId(), key.rpsLimit(), 1)) {
                return new QuotaDecision.Rejected("rps_exceeded", monthlyBudget.currentUsage(key.keyId()));
            }

            slotMayBeTaken = key.concurrencyLimit() != null;
            boolean concurrencyAcquired = key.concurrencyLimit() == null
                    || concurrencyCap.tryAcquire(key.keyId(), key.concurrencyLimit(), requestId);
            if (!concurrencyAcquired) {
                return new QuotaDecision.Rejected("concurrency_exceeded", monthlyBudget.currentUsage(key.keyId()));
            }

            if (key.monthlyTokenBudget() == null) {
                monthlyBudget.beginUnlimited(key.keyId(), requestId);
                return new QuotaDecision.Allowed(requestId, Long.MAX_VALUE, false);
            }

            tokensMayBeTaken = true;
            var reservation = monthlyBudget.checkAndReserve(key.keyId(), requestId, key.monthlyTokenBudget(), estimatedTokens);
            if (!reservation.accepted()) {
                tokensMayBeTaken = false;
                if (key.concurrencyLimit() != null) {
                    concurrencyCap.release(key.keyId(), requestId);
                }
                long remaining = Math.max(0, key.monthlyTokenBudget() - reservation.totalAfter());
                return new QuotaDecision.Rejected("budget_exceeded", remaining);
            }

            long remaining = Math.max(0, key.monthlyTokenBudget() - reservation.totalAfter());
            boolean nearLimit = SoftLimitCalculator.isNearMonthlyLimit(remaining, key.monthlyTokenBudget());
            return new QuotaDecision.Allowed(requestId, remaining, nearLimit);
        } catch (DataAccessException e) {
            if (tokensMayBeTaken) {
                giveBackLater("tokens", key.keyId(), requestId, () -> monthlyBudget.reconcile(key.keyId(), requestId, 0));
            }
            if (slotMayBeTaken) {
                giveBackLater("concurrency_slot", key.keyId(), requestId, () -> concurrencyCap.release(key.keyId(), requestId));
            }
            return new QuotaDecision.Rejected("quota_store_unavailable", 0);
        }
    }

    @Override
    public void reconcile(String keyId, String requestId, long actualTokens) {
        try {
            monthlyBudget.reconcile(keyId, requestId, actualTokens);
        } catch (DataAccessException e) {
            // Non-fatal, but nothing makes up for it: the estimate stays in
            // the monthly counter.
            monthlyBudget.forget(keyId, requestId);
            settleFailed("tokens", keyId, requestId, e);
        }
    }

    @Override
    public void releaseConcurrencySlot(String keyId, String requestId) {
        try {
            concurrencyCap.release(keyId, requestId);
        } catch (DataAccessException e) {
            // Non-fatal: the slot ages out at its deadline.
            settleFailed("concurrency_slot", keyId, requestId, e);
        }
    }

    @Override
    public void renewConcurrencySlot(String keyId, String requestId) {
        concurrencyCap.renew(keyId, requestId);
    }

    @Override
    public void renewConcurrencySlots(String keyId, Collection<String> requestIds) {
        concurrencyCap.renewAll(keyId, requestIds);
    }

    private void giveBackLater(String what, String keyId, String requestId, Runnable release) {
        later.giveBack(release, e -> {
            monthlyBudget.forget(keyId, requestId);
            settleFailed(what, keyId, requestId, e);
        });
    }

    private void settleFailed(String what, String keyId, String requestId, RuntimeException e) {
        log.warn("Could not settle the {} that request {} of key {} had reserved. A concurrency slot is held until its deadline; "
                        + "tokens stay counted against the key's month",
                what, requestId, keyId, e);
        onSettleFailure.accept(what);
    }
}
