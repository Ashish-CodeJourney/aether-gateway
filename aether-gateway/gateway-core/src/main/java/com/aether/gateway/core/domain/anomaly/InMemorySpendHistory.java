package com.aether.gateway.core.domain.anomaly;

import com.aether.gateway.core.port.SpendHistoryPort;

import java.math.BigDecimal;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/** Issue #116: spend history for one gateway instance (lite mode); forgotten on restart. */
public class InMemorySpendHistory implements SpendHistoryPort {

    private final long retentionBuckets;
    private final Map<String, NavigableMap<Long, BigDecimal>> spendByKey = new ConcurrentHashMap<>();

    public InMemorySpendHistory(long retentionBuckets) {
        this.retentionBuckets = retentionBuckets;
    }

    @Override
    public void add(String keyId, long bucket, BigDecimal costUsd) {
        NavigableMap<Long, BigDecimal> buckets = spendByKey.computeIfAbsent(keyId, k -> new ConcurrentSkipListMap<>());
        buckets.merge(bucket, costUsd, BigDecimal::add);
        buckets.headMap(bucket - retentionBuckets, true).clear();
    }

    @Override
    public BigDecimal sum(String keyId, long fromBucket, long toBucket) {
        NavigableMap<Long, BigDecimal> buckets = spendByKey.get(keyId);
        if (buckets == null || fromBucket > toBucket) {
            return BigDecimal.ZERO;
        }
        return buckets.subMap(fromBucket, true, toBucket, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
