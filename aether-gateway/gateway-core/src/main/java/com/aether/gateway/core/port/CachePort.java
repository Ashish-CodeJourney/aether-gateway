package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.ChatCompletionRequest;

import java.time.Duration;

/**
 * The response cache. gateway-proxy calls this port and never talks to
 * Redis, pgvector or the embedding model directly.
 * The entity/numeric guard and threshold gate are pure gateway-core
 * logic (see {@code EntityNumericGuard}, {@code CacheThresholdGate}),
 * but the adapter is responsible for invoking them against each
 * candidate before returning a {@code SemanticHit}, since only the
 * adapter has the stored entry's original prompt text to compare
 * against.
 *
 * <p>With {@link CacheMatching.ExactOnly} the adapter must neither
 * compute an embedding nor run a similarity search, on lookup or store.
 *
 * <p>An unavailable cache (Redis or Postgres down) means fail
 * open - the adapter must return {@code CacheDecision.Miss} rather than
 * throwing, letting the request proceed to the provider. This is the
 * opposite of {@code QuotaPort}'s fail-closed contract.
 */
public interface CachePort {

    CacheDecision lookup(String namespace, ChatCompletionRequest request, CacheMatching matching, boolean noCacheHeaderPresent);

    void store(String namespace, ChatCompletionRequest request, String responseBodyJson, Duration ttl, CacheMatching matching);

    /** Manually invalidates entries by key prefix within a namespace. Returns the number of entries removed. */
    long invalidateByPrefix(String namespace, String keyPrefix);

    /** The number of live (non-expired) entries in a namespace, as reported by {@code GET /admin/cache/stats}. */
    long countEntries(String namespace);
}
