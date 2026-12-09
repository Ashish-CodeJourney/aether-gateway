package com.aether.gateway.quota;

import com.aether.gateway.core.port.McpToolCallRateLimitPort;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class McpToolCallRateLimitContract {

    private static final Instant START = Instant.parse("2026-12-01T12:00:10Z");

    protected abstract McpToolCallRateLimitPort limiter();

    private static String key() {
        return UUID.randomUUID().toString();
    }

    @Test
    void allowsUpToTheLimitInAMinuteThenRefusesUntilTheNextMinute() {
        String key = key();
        var limiter = limiter();

        assertThat(limiter.tryAcquire(key, 2, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire(key, 2, START.plusSeconds(5)).allowed()).isTrue();
        var refused = limiter.tryAcquire(key, 2, START.plusSeconds(10));
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfter()).isEqualTo(Duration.ofSeconds(40));

        assertThat(limiter.tryAcquire(key, 2, START.plusSeconds(50)).allowed()).isTrue();
    }

    @Test
    void countsEachKeySeparately() {
        String first = key();
        String second = key();
        var limiter = limiter();

        assertThat(limiter.tryAcquire(first, 1, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire(second, 1, START).allowed()).isTrue();
        assertThat(limiter.tryAcquire(first, 1, START).allowed()).isFalse();
    }

    @Test
    void limitersOverTheSameStoreShareTheCount() {
        String key = key();

        assertThat(limiter().tryAcquire(key, 1, START).allowed()).isTrue();
        assertThat(limiter().tryAcquire(key, 1, START).allowed()).isFalse();
    }

}
