package com.aether.gateway.core.domain.experiment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;

/**
 * Issue #29: a route's shadow mirror. {@code percent} of its requests are also sent, after the client has its
 * answer, to the {@code candidateRoute}; shadow calls stop for the rest of the UTC day once their cost reaches
 * {@code dailyBudgetUsd}. An optional {@code judgeRoute} scores the candidate's output against the primary's.
 */
public record ShadowPolicy(String candidateRoute, double percent, BigDecimal dailyBudgetUsd, Optional<String> judgeRoute) {

    private static final long BUCKETS = 1_000_000L;

    public ShadowPolicy {
        if (candidateRoute == null || candidateRoute.isBlank()) {
            throw new IllegalArgumentException("A shadow needs a candidate route");
        }
        if (Double.isNaN(percent) || percent < 0 || percent > 100) {
            throw new IllegalArgumentException("A shadow percent must be between 0 and 100");
        }
        if (dailyBudgetUsd == null || dailyBudgetUsd.signum() < 0) {
            throw new IllegalArgumentException("A shadow needs a daily budget of zero or more");
        }
        judgeRoute = judgeRoute == null ? Optional.empty() : judgeRoute.filter(route -> !route.isBlank());
    }

    /** Sampling is a hash of the request id, so a request is mirrored (or not) the same way on every replica. */
    public boolean mirrors(String requestId) {
        long bucket = Long.remainderUnsigned(hash(requestId), BUCKETS);
        return bucket < Math.round(percent / 100.0 * BUCKETS);
    }

    public boolean withinBudget(BigDecimal spentTodayUsd) {
        return spentTodayUsd.compareTo(dailyBudgetUsd) < 0;
    }

    private static long hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            long result = 0;
            for (int i = 0; i < Long.BYTES; i++) {
                result = (result << 8) | (digest[i] & 0xFF);
            }
            return result;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
