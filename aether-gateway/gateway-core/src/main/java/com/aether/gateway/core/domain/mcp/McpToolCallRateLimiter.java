package com.aether.gateway.core.domain.mcp;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class McpToolCallRateLimiter {

    public record Decision(boolean allowed, Duration retryAfter) {
    }

    private record Window(long minute, int count) {
    }

    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    public Decision tryAcquire(String keyId, int limitPerMinute, Instant now) {
        long minute = now.getEpochSecond() / 60;
        Window window = windows.compute(keyId, (k, current) -> current == null || current.minute() != minute
                ? new Window(minute, 1)
                : new Window(minute, current.count() + 1));
        if (window.count() <= limitPerMinute) {
            return new Decision(true, Duration.ZERO);
        }
        return new Decision(false, Duration.ofSeconds((minute + 1) * 60 - now.getEpochSecond()));
    }
}
