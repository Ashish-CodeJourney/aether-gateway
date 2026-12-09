package com.aether.gateway.core.domain.anomaly;

import com.aether.gateway.core.port.SpendHistoryPort;

import java.math.BigDecimal;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/** Issue #116: spend history for one gateway instance (lite mode); forgotten on restart. */
public class InMemorySpendHistory implements SpendHistoryPort {

    private final long fineRetention;
    private final long coarseRetention;
    private final Map<String, NavigableMap<Long, BigDecimal>> fineByKey = new ConcurrentHashMap<>();
    private final Map<String, NavigableMap<Long, BigDecimal>> coarseByKey = new ConcurrentHashMap<>();

    public InMemorySpendHistory(long fineRetention, long coarseRetention) {
        this.fineRetention = fineRetention;
        this.coarseRetention = coarseRetention;
    }

    @Override
    public void add(String keyId, long bucket, BigDecimal costUsd) {
        addTo(fineByKey, keyId, bucket, costUsd, fineRetention);
        addTo(coarseByKey, keyId, Math.floorDiv(bucket, COARSE_FACTOR), costUsd, coarseRetention);
    }

    @Override
    public BigDecimal sum(String keyId, long fromBucket, long toBucket) {
        return sumOf(fineByKey.get(keyId), fromBucket, toBucket);
    }

    @Override
    public BigDecimal sumCoarse(String keyId, long fromCoarse, long toCoarse) {
        return sumOf(coarseByKey.get(keyId), fromCoarse, toCoarse);
    }

    private static void addTo(Map<String, NavigableMap<Long, BigDecimal>> byKey, String keyId, long bucket, BigDecimal cost, long retention) {
        NavigableMap<Long, BigDecimal> buckets = byKey.computeIfAbsent(keyId, k -> new ConcurrentSkipListMap<>());
        buckets.merge(bucket, cost, BigDecimal::add);
        buckets.headMap(bucket - retention, true).clear();
    }

    private static BigDecimal sumOf(NavigableMap<Long, BigDecimal> buckets, long from, long to) {
        if (buckets == null || from > to) {
            return BigDecimal.ZERO;
        }
        return buckets.subMap(from, true, to, true).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
