package com.aether.gateway.core.domain.mcp;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class McpToolCallRateLimiterTest {

    private static final Instant START = Instant.parse("2026-12-01T12:00:10Z");

    @Test
    void allowsUpToTheLimitInAMinuteThenRefusesUntilTheNextMinute() {
        var limiter = new McpToolCallRateLimiter();

        assertThat(limiter.tryAcquire("k", 2, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", 2, START.plusSeconds(5)).allowed()).isTrue();
        var refused = limiter.tryAcquire("k", 2, START.plusSeconds(10));
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfter()).isEqualTo(Duration.ofSeconds(40));

        assertThat(limiter.tryAcquire("k", 2, START.plusSeconds(50)).allowed()).isTrue();
    }

    @Test
    void countsEachKeySeparately() {
        var limiter = new McpToolCallRateLimiter();

        assertThat(limiter.tryAcquire("a", 1, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire("b", 1, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire("a", 1, START).allowed()).isFalse();
    }
}
