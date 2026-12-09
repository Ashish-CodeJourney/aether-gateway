package com.aether.gateway.core.domain.experiment;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Issue #29: a shadowed route's totals against its candidate: mirrored calls, candidate errors, candidate and primary
 * latency, shadow spend (candidate plus judge), and the judge's scores.
 */
public record ShadowStats(String route, String candidateRoute, long mirrored, long errors, long totalLatencyMs,
                          long totalPrimaryLatencyMs, BigDecimal costUsd, long judged, long totalJudgeScore) {

    public double errorRate() {
        return mirrored == 0 ? 0.0 : (double) errors / mirrored;
    }

    public double averageLatencyMs() {
        return mirrored == 0 ? 0.0 : (double) totalLatencyMs / mirrored;
    }

    public double averagePrimaryLatencyMs() {
        return mirrored == 0 ? 0.0 : (double) totalPrimaryLatencyMs / mirrored;
    }

    public Double averageJudgeScore() {
        return judged == 0 ? null : (double) totalJudgeScore / judged;
    }

    public static List<ShadowStats> totalsOf(List<ShadowRecord> records) {
        Map<List<String>, ShadowStats> byPair = records.stream().collect(Collectors.toMap(
                r -> List.of(r.route(), r.candidateRoute()), ShadowStats::of, ShadowStats::plus));
        return byPair.values().stream()
                .sorted(Comparator.comparing(ShadowStats::route).thenComparing(ShadowStats::candidateRoute))
                .toList();
    }

    private static ShadowStats of(ShadowRecord r) {
        return new ShadowStats(r.route(), r.candidateRoute(), 1, "OK".equals(r.status()) ? 0 : 1, r.latencyMs(),
                r.primaryLatencyMs(), r.totalCostUsd(), r.judgeScore() == null ? 0 : 1, r.judgeScore() == null ? 0 : r.judgeScore());
    }

    private ShadowStats plus(ShadowStats o) {
        return new ShadowStats(route, candidateRoute, mirrored + o.mirrored, errors + o.errors, totalLatencyMs + o.totalLatencyMs,
                totalPrimaryLatencyMs + o.totalPrimaryLatencyMs, costUsd.add(o.costUsd), judged + o.judged, totalJudgeScore + o.totalJudgeScore);
    }
}
