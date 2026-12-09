package com.aether.gateway.quota;

import com.aether.gateway.core.port.McpToolCallRateLimitPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class RedisMcpToolCallRateLimiter implements McpToolCallRateLimitPort {

    private static final RedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
              redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            return count
            """, Long.class);
    private static final int WINDOW_TTL_SECONDS = 120;

    private final StringRedisTemplate redis;

    public RedisMcpToolCallRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Decision tryAcquire(String keyId, int limitPerMinute, Instant now) {
        long minute = now.getEpochSecond() / 60;
        Long count = redis.execute(INCREMENT, List.of("mcp:tool-calls:" + keyId + ":" + minute),
                String.valueOf(WINDOW_TTL_SECONDS));
        if (count != null && count <= limitPerMinute) {
            return new Decision(true, Duration.ZERO);
        }
        return new Decision(false, Duration.ofSeconds((minute + 1) * 60 - now.getEpochSecond()));
    }
}
