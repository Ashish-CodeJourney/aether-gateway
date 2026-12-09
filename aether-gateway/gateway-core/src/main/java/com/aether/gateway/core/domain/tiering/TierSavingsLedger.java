package com.aether.gateway.core.domain.tiering;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Issue #28: running totals of tiered-route cost and estimated savings per route, since the gateway started. */
public final class TierSavingsLedger {

    public record RouteSavings(String route, long requests, long cheapRequests, BigDecimal costUsd, BigDecimal estimatedSavingsUsd) {

        static RouteSavings first(String route, Tier tier, BigDecimal costUsd, BigDecimal savedUsd) {
            return new RouteSavings(route, 1, tier == Tier.CHEAP ? 1 : 0, costUsd, savedUsd);
        }

        RouteSavings plus(RouteSavings other) {
            return new RouteSavings(route, requests + other.requests, cheapRequests + other.cheapRequests,
                    costUsd.add(other.costUsd), estimatedSavingsUsd.add(other.estimatedSavingsUsd));
        }
    }

    private final ConcurrentMap<String, RouteSavings> byRoute = new ConcurrentHashMap<>();

    public void record(String route, Tier servedBy, BigDecimal costUsd, BigDecimal savedUsd) {
        byRoute.merge(route, RouteSavings.first(route, servedBy, costUsd, savedUsd), RouteSavings::plus);
    }

    public List<RouteSavings> snapshot() {
        return byRoute.values().stream().sorted(Comparator.comparing(RouteSavings::route)).toList();
    }
}
