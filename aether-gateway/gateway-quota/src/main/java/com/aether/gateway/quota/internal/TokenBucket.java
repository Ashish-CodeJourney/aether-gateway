package com.aether.gateway.quota.internal;

import java.time.Duration;
import java.time.Instant;

/** The same continuous-refill bucket as lua/token_bucket.lua, as an immutable value. */
public record TokenBucket(double tokens, Instant lastRefill) {

    public static TokenBucket full(int ratePerSecond, Instant now) {
        return new TokenBucket(ratePerSecond, now);
    }

    public TokenBucket refilled(int ratePerSecond, Instant now) {
        double elapsedSeconds = Math.max(0, Duration.between(lastRefill, now).toNanos()) / 1_000_000_000.0;
        return new TokenBucket(Math.min(ratePerSecond, tokens + elapsedSeconds * ratePerSecond), now);
    }

    public boolean hasToken() {
        return tokens >= 1;
    }

    public TokenBucket withOneTokenTaken() {
        return new TokenBucket(tokens - 1, lastRefill);
    }
}
