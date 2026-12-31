package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.internal.InMemoryQuota;

import java.time.Duration;
import java.time.InstantSource;

/**
 * Lite mode: quota enforcement for a single process. Each
 * key's RPS, concurrency and budget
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

    private final InMemoryQuota quota;

    public InMemoryQuotaAdapter(InstantSource clock) {
        this(clock, DEFAULT_LEASE);
    }

    /** {@code lease}: how long a concurrency slot is held unless it is renewed or released. */
    public InMemoryQuotaAdapter(InstantSource clock, Duration lease) {
        this.quota = new InMemoryQuota(clock, lease);
    }

    @Override
    public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
        return quota.checkAndReserve(key, requestId, estimatedTokens);
    }

    @Override
    public void reconcile(String keyId, String requestId, long actualTokens) {
        quota.reconcile(keyId, requestId, actualTokens);
    }

    @Override
    public void releaseConcurrencySlot(String keyId, String requestId) {
        quota.releaseConcurrencySlot(keyId, requestId);
    }

    @Override
    public void renewConcurrencySlot(String keyId, String requestId) {
        quota.renewConcurrencySlot(keyId, requestId);
    }
}
