package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;

import java.util.Collection;

/**
 * Quota enforcement for API keys. gateway-router calls this port and
 * never talks to Redis directly, so a fake implementation can stand in
 * for it with no Redis at all.
 */
public interface QuotaPort {

    /**
     * Checks the key's requests-per-second and concurrency limits and
     * checks and reserves its monthly budget, all atomically. On any
     * rejection, no state is left reserved (the adapter is responsible
     * for cleaning up any partial reservation, e.g. a concurrency slot
     * added before a later budget check failed).
     */
    QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens);

    /**
     * Replaces the reservation with actual usage once known, however long
     * that took. The usage is charged to the month in which the request
     * reserved its tokens. Usage nothing was reserved for is charged in
     * full, to the month it is reported in.
     */
    void reconcile(String keyId, String requestId, long actualTokens);

    /** Always called on request completion, success or failure, to free the concurrency slot. */
    void releaseConcurrencySlot(String keyId, String requestId);

    /**
     * Called every now and then while a request is running, so that its
     * concurrency slot is kept: a slot that is neither renewed nor
     * released frees itself after a while, because the gateway that held
     * it may have died. Does nothing for a request without a slot. A store
     * whose slots do not free themselves needs not implement it.
     */
    default void renewConcurrencySlot(String keyId, String requestId) {
    }

    /**
     * {@link #renewConcurrencySlot} for many requests of one key. A store
     * that is asked over a network should answer in one round trip or a few,
     * since the gateway calls this every now and then with everything the
     * key has in flight. The caller gives up a call that takes too long by
     * interrupting it.
     */
    default void renewConcurrencySlots(String keyId, Collection<String> requestIds) {
        requestIds.forEach(requestId -> renewConcurrencySlot(keyId, requestId));
    }
}
