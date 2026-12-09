package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Issue #29: mirrored requests' records, the shadow budget's spend, and per-route totals for the console. */
public interface ShadowRecordPort {

    void save(ShadowRecord record);

    /** Candidate plus judge cost of a route's shadow calls made at or after {@code since}. */
    BigDecimal spentSince(String route, Instant since);

    /** A route's records, newest first. */
    List<ShadowRecord> recent(String route, int limit);

    /** Deletes records created before {@code cutoff}; returns how many were deleted. */
    int deleteOlderThan(Instant cutoff);

    /** Totals per shadowed route and candidate, ordered by route then candidate. */
    List<ShadowStats> shadowStats();
}
