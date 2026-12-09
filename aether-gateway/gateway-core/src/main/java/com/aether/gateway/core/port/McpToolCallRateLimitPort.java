package com.aether.gateway.core.port;

import java.time.Duration;
import java.time.Instant;

public interface McpToolCallRateLimitPort {

    record Decision(boolean allowed, Duration retryAfter) {
    }

    Decision tryAcquire(String keyId, int limitPerMinute, Instant now);
}
