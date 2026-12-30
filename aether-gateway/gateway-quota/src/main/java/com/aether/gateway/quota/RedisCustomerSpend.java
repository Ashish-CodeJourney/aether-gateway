package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Per-customer monthly spend in Redis, reserved atomically by
 * customer_budget_reserve.lua. What a request holds is released and
 * renewed by the object that reserved it, which remembers where it is
 * held; a hold that is neither ages out one lease after it was made or
 * last renewed. A cost is charged to the UTC month it is reported in, as
 * in the request log.
 */
public class RedisCustomerSpend implements CustomerSpendPort {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM").withZone(ZoneOffset.UTC);
    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(5);
    private static final Duration MONTHLY_COUNTER_TTL = Duration.ofDays(40);
    /** Many times as long as a command can be on its way: the Redis client gives one up after its timeout, a minute by default. */
    private static final Duration CHARGE_REMEMBERED = Duration.ofMinutes(10);

    private final StringRedisTemplate redisTemplate;
    private final Duration lease;
    private final InstantSource clock;
    private final Map<String, String> holdsByRequest = new ConcurrentHashMap<>();

    public RedisCustomerSpend(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_LEASE);
    }

    /** {@code lease}: how long a request's share of the budget is held unless it is renewed or released. */
    public RedisCustomerSpend(StringRedisTemplate redisTemplate, Duration lease) {
        this(redisTemplate, lease, InstantSource.system());
    }

    RedisCustomerSpend(StringRedisTemplate redisTemplate, Duration lease, InstantSource clock) {
        this.redisTemplate = redisTemplate;
        this.lease = lease;
        this.clock = clock;
    }

    @Override
    public boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
        String prefix = prefix(keyId, customerId);
        String holds = prefix + ":reserved";
        holdsByRequest.put(requestId, holds);
        Long admitted = redisTemplate.execute(
                LuaScripts.CUSTOMER_BUDGET_RESERVE,
                List.of(prefix + ":spent", holds),
                String.valueOf(micros(limitUsd)),
                String.valueOf(micros(estimateUsd)),
                requestId,
                String.valueOf(lease.toSeconds()),
                String.valueOf(MONTHLY_COUNTER_TTL.toSeconds()));
        if (admitted != null && admitted == 1L) {
            return true;
        }
        holdsByRequest.remove(requestId);
        return false;
    }

    @Override
    public void release(String requestId) {
        String holds = holdsByRequest.remove(requestId);
        if (holds != null) {
            redisTemplate.opsForHash().delete(holds, requestId);
        }
    }

    @Override
    public void renew(String requestId) {
        renewAll(List.of(requestId));
    }

    /** One round trip for each customer they are of. */
    @Override
    public void renewAll(Collection<String> requestIds) {
        Map<Optional<String>, List<String>> requestsByHolds = requestIds.stream()
                .collect(Collectors.groupingBy(requestId -> Optional.ofNullable(holdsByRequest.get(requestId))));
        requestsByHolds.forEach((holds, requests) -> holds.ifPresent(key -> redisTemplate.execute(
                LuaScripts.CUSTOMER_BUDGET_RENEW,
                List.of(key),
                Stream.concat(Stream.of(String.valueOf(lease.toSeconds())), requests.stream()).toArray())));
    }

    @Override
    public void charge(String keyId, String customerId, BigDecimal costUsd) {
        String prefix = prefix(keyId, customerId);
        redisTemplate.execute(
                LuaScripts.CUSTOMER_BUDGET_CHARGE,
                List.of(prefix + ":spent", prefix + ":charged:" + UUID.randomUUID()),
                String.valueOf(micros(costUsd)),
                String.valueOf(MONTHLY_COUNTER_TTL.toSeconds()),
                String.valueOf(CHARGE_REMEMBERED.toSeconds()));
    }

    @Override
    public BigDecimal spentThisMonth(String keyId, String customerId) {
        String value = redisTemplate.opsForValue().get(prefix(keyId, customerId) + ":spent");
        return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(Long.parseLong(value), 6);
    }

    private static long micros(BigDecimal usd) {
        return usd.movePointRight(6).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private String prefix(String keyId, String customerId) {
        return "cb:{" + keyId + ":" + customerId + "}:" + YYYYMM.format(clock.instant());
    }
}
