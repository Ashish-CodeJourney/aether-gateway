package com.aether.gateway.core.port;

import java.math.BigDecimal;

/**
 * Issue #116: per-key spend in fixed-width time buckets, for spend anomaly
 * detection. Buckets are consecutive indices (the monitor decides their
 * width); a store keeps a fixed number of recent buckets per key and drops
 * older ones. Shared stores (Redis) give every replica the same history.
 */
public interface SpendHistoryPort {

    void add(String keyId, long bucket, BigDecimal costUsd);

    /** Spend in buckets {@code fromBucket..toBucket}, both inclusive; zero when there is none. */
    BigDecimal sum(String keyId, long fromBucket, long toBucket);
}
