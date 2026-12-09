package com.aether.gateway.core.port;

import java.math.BigDecimal;

/**
 * Issue #116: per-key spend in fixed-width time buckets, for spend anomaly
 * detection. Every fine bucket (the monitor's ten seconds) also counts
 * towards coarse bucket {@code bucket / COARSE_FACTOR} (five minutes), so
 * a short window is read from fine buckets and a long baseline from a few
 * hundred coarse ones. A store keeps a fixed number of recent buckets of
 * each kind per key and drops older ones. Shared stores (Redis) give every
 * replica the same history.
 */
public interface SpendHistoryPort {

    long COARSE_FACTOR = 30;

    void add(String keyId, long bucket, BigDecimal costUsd);

    /** Spend in fine buckets {@code fromBucket..toBucket}, both inclusive; zero when there is none. */
    BigDecimal sum(String keyId, long fromBucket, long toBucket);

    /** Spend in coarse buckets {@code fromCoarse..toCoarse}, both inclusive; zero when there is none. */
    BigDecimal sumCoarse(String keyId, long fromCoarse, long toCoarse);
}
