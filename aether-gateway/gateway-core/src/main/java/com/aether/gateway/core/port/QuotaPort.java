package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;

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

    /** Replaces the reservation with actual usage once known. */
    void reconcile(String keyId, String requestId, long actualTokens);

    /** Always called on request completion, success or failure, to free the concurrency slot. */
    void releaseConcurrencySlot(String keyId, String requestId);
}
