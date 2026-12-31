package com.aether.gateway.quota;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Monthly token budget with reservation and reconciliation, backed by
 * budget_reserve.lua and budget_reconcile.lua.
 *
 * <p>A request is charged to the UTC month in which it reserved its
 * tokens, whenever it ends. This object remembers the month and the
 * estimate of each request it has reserved for, so that settling needs
 * nothing that could have expired in Redis meanwhile. Redis keeps the
 * reservation too: it makes a repeated command harmless, and lets a
 * request be settled that this object does not know.
 */
public class RedisMonthlyBudget {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final Duration COUNTER_KEPT = Duration.ofDays(40);
    /** Many times as long as a command can be on its way: the Redis client gives one up after its timeout, a minute by default. */
    private static final Duration SETTLED_KEPT = Duration.ofMinutes(10);

    private final StringRedisTemplate redisTemplate;
    private final InstantSource clock;
    private final Map<Request, Taken> taken = new ConcurrentHashMap<>();

    private record Request(String keyId, String requestId) {
    }

    private record Taken(YearMonth month, long tokens) {
    }

    public RedisMonthlyBudget(StringRedisTemplate redisTemplate) {
        this(redisTemplate, InstantSource.system());
    }

    public RedisMonthlyBudget(StringRedisTemplate redisTemplate, InstantSource clock) {
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    public record ReservationResult(boolean accepted, long totalAfter) {
    }

    /**
     * When this throws, Redis may have reserved the tokens all the same;
     * {@link #reconcile} with a usage of 0 then gives back what there is.
     */
    @SuppressWarnings("unchecked")
    public ReservationResult checkAndReserve(String keyId, String requestId, long budget, long estimatedTokens) {
        Request request = new Request(keyId, requestId);
        YearMonth month = currentMonth();
        taken.put(request, new Taken(month, 0));

        List<Long> result = (List<Long>) redisTemplate.execute(
                LuaScripts.BUDGET_RESERVE,
                keysOf(request, month),
                String.valueOf(budget),
                String.valueOf(estimatedTokens),
                String.valueOf(COUNTER_KEPT.toSeconds()));

        boolean accepted = result.get(0) == 1L;
        if (accepted) {
            taken.put(request, new Taken(month, estimatedTokens));
        } else {
            taken.remove(request);
        }
        return new ReservationResult(accepted, result.get(1));
    }

    /** Remembers when a request began that reserves no tokens, because its key has no budget; its usage is counted all the same. */
    void beginUnlimited(String keyId, String requestId) {
        taken.put(new Request(keyId, requestId), new Taken(currentMonth(), 0));
    }

    /** Replaces the reservation with the actual usage, once: a repeated call for a request changes nothing for ten minutes. */
    public void reconcile(String keyId, String requestId, long actualTokens) {
        Request request = new Request(keyId, requestId);
        Taken held = Optional.ofNullable(taken.get(request)).orElseGet(() -> new Taken(monthOfUnknown(request), 0));
        redisTemplate.execute(
                LuaScripts.BUDGET_RECONCILE,
                keysOf(request, held.month()),
                String.valueOf(actualTokens),
                String.valueOf(held.tokens()),
                String.valueOf(SETTLED_KEPT.toSeconds()),
                String.valueOf(COUNTER_KEPT.toSeconds()));
        taken.remove(request);
    }

    /** For a request that will not be settled any more. */
    void forget(String keyId, String requestId) {
        taken.remove(new Request(keyId, requestId));
    }

    public long currentUsage(String keyId) {
        String value = redisTemplate.opsForValue().get(counterKey(keyId, currentMonth()));
        return value == null ? 0 : Long.parseLong(value);
    }

    /** Last month if Redis knows the request from then; otherwise usage that was never reserved belongs to this month. */
    private YearMonth monthOfUnknown(Request request) {
        YearMonth thisMonth = currentMonth();
        YearMonth lastMonth = thisMonth.minusMonths(1);
        Long known = redisTemplate.countExistingKeys(List.of(reservationKey(request, lastMonth), settledKey(request, lastMonth)));
        return known != null && known > 0 ? lastMonth : thisMonth;
    }

    private YearMonth currentMonth() {
        Instant now = clock.instant();
        return YearMonth.from(now.atZone(ZoneOffset.UTC));
    }

    private static List<String> keysOf(Request request, YearMonth month) {
        return List.of(counterKey(request.keyId(), month), reservationKey(request, month), settledKey(request, month));
    }

    private static String counterKey(String keyId, YearMonth month) {
        return "q:tokens:" + keyId + ":" + YYYYMM.format(month);
    }

    private static String reservationKey(Request request, YearMonth month) {
        return "q:reserved:{" + counterKey(request.keyId(), month) + "}:" + request.requestId();
    }

    private static String settledKey(Request request, YearMonth month) {
        return "q:settled:{" + counterKey(request.keyId(), month) + "}:" + request.requestId();
    }
}
