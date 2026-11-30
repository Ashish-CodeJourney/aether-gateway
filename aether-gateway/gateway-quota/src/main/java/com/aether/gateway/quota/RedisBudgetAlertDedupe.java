package com.aether.gateway.quota;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

public class RedisBudgetAlertDedupe implements BudgetAlertDedupePort {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final Duration MARKER_TTL = Duration.ofDays(40);

    private final StringRedisTemplate redisTemplate;

    public RedisBudgetAlertDedupe(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean markFired(String keyId, YearMonth month, String alertId) {
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key(keyId, month, alertId), "1", MARKER_TTL));
    }

    @Override
    public void release(String keyId, YearMonth month, String alertId) {
        redisTemplate.delete(key(keyId, month, alertId));
    }

    private static String key(String keyId, YearMonth month, String alertId) {
        return "q:alert:" + keyId + ":" + YYYYMM.format(month) + ":" + alertId;
    }
}
