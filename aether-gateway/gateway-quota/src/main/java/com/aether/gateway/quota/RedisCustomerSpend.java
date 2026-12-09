package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Issue #109: per-customer monthly spend in Redis, reserved atomically by customer_budget_reserve.lua. */
public class RedisCustomerSpend implements CustomerSpendPort {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM").withZone(ZoneOffset.UTC);
    private static final Duration RESERVATION_TTL = Duration.ofMinutes(5);
    private static final Duration MONTHLY_COUNTER_TTL = Duration.ofDays(40);

    private final StringRedisTemplate redisTemplate;

    public RedisCustomerSpend(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
        String prefix = prefix(keyId, customerId);
        Long admitted = redisTemplate.execute(
                LuaScripts.CUSTOMER_BUDGET_RESERVE,
                List.of(prefix + ":spent", prefix + ":reserved", reservationKey(requestId)),
                String.valueOf(micros(limitUsd)),
                String.valueOf(micros(estimateUsd)),
                requestId,
                String.valueOf(RESERVATION_TTL.toSeconds()),
                String.valueOf(MONTHLY_COUNTER_TTL.toSeconds()));
        return admitted != null && admitted == 1L;
    }

    @Override
    public void release(String requestId) {
        redisTemplate.execute(LuaScripts.CUSTOMER_BUDGET_RELEASE, List.of(reservationKey(requestId)), requestId);
    }

    @Override
    public void charge(String keyId, String customerId, BigDecimal costUsd) {
        String spentKey = prefix(keyId, customerId) + ":spent";
        redisTemplate.opsForValue().increment(spentKey, micros(costUsd));
        redisTemplate.expire(spentKey, MONTHLY_COUNTER_TTL);
    }

    @Override
    public BigDecimal spentThisMonth(String keyId, String customerId) {
        String value = redisTemplate.opsForValue().get(prefix(keyId, customerId) + ":spent");
        return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(Long.parseLong(value), 6);
    }

    private static long micros(BigDecimal usd) {
        return usd.movePointRight(6).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static String prefix(String keyId, String customerId) {
        return "cb:{" + keyId + ":" + customerId + "}:" + YYYYMM.format(Instant.now());
    }

    private static String reservationKey(String requestId) {
        return "cb:reservation:" + requestId;
    }
}
