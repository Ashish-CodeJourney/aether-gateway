package com.aether.gateway.core.domain.experiment;

import com.aether.gateway.core.domain.RequestLogEntry;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Issue #29: one A/B arm's totals from the request log, for the console's per-arm comparison. */
public record ArmStats(String route, String arm, long requests, long errors, long totalLatencyMs, BigDecimal costUsd) {

    public double errorRate() {
        return requests == 0 ? 0.0 : (double) errors / requests;
    }

    public double averageLatencyMs() {
        return requests == 0 ? 0.0 : (double) totalLatencyMs / requests;
    }

    public BigDecimal averageCostUsd() {
        return requests == 0 ? BigDecimal.ZERO : costUsd.divide(BigDecimal.valueOf(requests), MathContext.DECIMAL64);
    }

    /** Totals per (route, arm) over the entries that carry an arm, ordered by route then arm. */
    public static List<ArmStats> totalsOf(List<RequestLogEntry> entries) {
        Map<List<String>, ArmStats> byArm = entries.stream()
                .filter(entry -> entry.abArm() != null)
                .collect(Collectors.toMap(
                        entry -> List.of(entry.routeAlias(), entry.abArm()),
                        ArmStats::of,
                        ArmStats::plus));
        return byArm.values().stream()
                .sorted(Comparator.comparing(ArmStats::route).thenComparing(ArmStats::arm))
                .toList();
    }

    private static ArmStats of(RequestLogEntry entry) {
        return new ArmStats(entry.routeAlias(), entry.abArm(), 1, "OK".equals(entry.status()) ? 0 : 1,
                entry.totalMs() == null ? 0 : entry.totalMs(), entry.costUsd() == null ? BigDecimal.ZERO : entry.costUsd());
    }

    private ArmStats plus(ArmStats other) {
        return new ArmStats(route, arm, requests + other.requests, errors + other.errors,
                totalLatencyMs + other.totalLatencyMs, costUsd.add(other.costUsd));
    }
}
