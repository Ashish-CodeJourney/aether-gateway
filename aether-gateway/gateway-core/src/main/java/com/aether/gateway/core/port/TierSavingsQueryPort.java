package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.tiering.TierSavingsLedger.RouteSavings;

import java.util.List;

/** Issue #28: tiered routes' cost and estimated savings, totalled per route from the request log, ordered by route. */
public interface TierSavingsQueryPort {
    List<RouteSavings> tierSavingsByRoute();
}
