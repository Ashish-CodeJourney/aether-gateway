package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.ShadowRecordPort;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/** Issue #29: shadow records in a bounded ring buffer, for tests and gateways run without a database. */
public class InMemoryShadowRecordStore implements ShadowRecordPort {

    private final int capacity;
    private final Deque<ShadowRecord> records = new ArrayDeque<>();

    public InMemoryShadowRecordStore(int capacity) {
        this.capacity = capacity;
    }

    @Override
    public synchronized void save(ShadowRecord record) {
        records.addLast(record);
        while (records.size() > capacity) {
            records.removeFirst();
        }
    }

    @Override
    public BigDecimal spentSince(String route, Instant since) {
        return snapshot().stream()
                .filter(r -> r.route().equals(route) && !r.createdAt().isBefore(since))
                .map(ShadowRecord::totalCostUsd)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    public List<ShadowRecord> recent(String route, int limit) {
        List<ShadowRecord> all = snapshot();
        return all.stream()
                .filter(r -> r.route().equals(route))
                .sorted(Comparator.comparing(ShadowRecord::createdAt).thenComparing(all::indexOf).reversed())
                .limit(Math.max(0, limit))
                .toList();
    }

    @Override
    public synchronized int deleteOlderThan(Instant cutoff) {
        int before = records.size();
        records.removeIf(r -> r.createdAt().isBefore(cutoff));
        return before - records.size();
    }

    @Override
    public List<ShadowStats> shadowStats() {
        return ShadowStats.totalsOf(snapshot());
    }

    private synchronized List<ShadowRecord> snapshot() {
        return List.copyOf(records);
    }
}
