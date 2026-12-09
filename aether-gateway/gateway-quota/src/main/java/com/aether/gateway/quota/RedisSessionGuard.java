package com.aether.gateway.quota;

import com.aether.gateway.core.domain.RunLimits;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.port.SessionGuardPort;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

public class RedisSessionGuard implements SessionGuardPort {

    static final Duration IDLE_TTL = Duration.ofHours(24);
    private static final int MICROS_SCALE = 6;
    private static final String UNCAPPED = "-1";

    private final StringRedisTemplate redisTemplate;

    public RedisSessionGuard(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    @SuppressWarnings("unchecked")
    public SessionAdmission admit(String keyId, SessionId sessionId, SessionLimits limits) {
        try {
            List<Long> result = (List<Long>) redisTemplate.execute(
                    LuaScripts.SESSION_ADMIT,
                    List.of(keyOf(keyId, sessionId)),
                    limits.maxSpendUsd() == null ? UNCAPPED : String.valueOf(toMicros(limits.maxSpendUsd(), RoundingMode.CEILING)),
                    capOf(limits.maxTurns()),
                    capOf(limits.maxTokens()),
                    String.valueOf(IDLE_TTL.toSeconds()));
            SessionTotals totals = new SessionTotals(result.get(1), result.get(2), fromMicros(result.get(3)));
            return switch (result.get(0).intValue()) {
                case 0 -> new SessionAdmission.Admitted(totals);
                case 1 -> new SessionAdmission.Rejected(SessionRejection.BUDGET_EXCEEDED, totals);
                default -> new SessionAdmission.Rejected(SessionRejection.TURN_LIMIT, totals);
            };
        } catch (DataAccessException e) {
            return new SessionAdmission.Rejected(SessionRejection.STORE_UNAVAILABLE, SessionTotals.EMPTY);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<SessionTotals> recordUsage(String keyId, SessionId sessionId, long tokens, BigDecimal costUsd) {
        try {
            List<Long> result = (List<Long>) redisTemplate.execute(
                    LuaScripts.SESSION_USAGE,
                    List.of(keyOf(keyId, sessionId)),
                    String.valueOf(tokens),
                    String.valueOf(toMicros(costUsd, RoundingMode.HALF_UP)),
                    String.valueOf(IDLE_TTL.toSeconds()));
            return Optional.of(new SessionTotals(result.get(0), result.get(1), fromMicros(result.get(2))));
        } catch (DataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public void releaseTurn(String keyId, SessionId sessionId) {
        try {
            redisTemplate.execute(LuaScripts.SESSION_RELEASE, List.of(keyOf(keyId, sessionId)));
        } catch (DataAccessException e) {
            return;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public RunLimits fixRunLimits(String keyId, SessionId sessionId, RunLimits requested) {
        try {
            List<Long> result = (List<Long>) redisTemplate.execute(
                    LuaScripts.SESSION_RUN_LIMITS,
                    List.of(keyOf(keyId, sessionId)),
                    requested.budgetUsd() == null ? UNCAPPED : String.valueOf(toMicros(requested.budgetUsd(), RoundingMode.FLOOR)),
                    capOf(requested.maxSteps()),
                    String.valueOf(IDLE_TTL.toSeconds()));
            return new RunLimits(
                    result.get(0) < 0 ? null : fromMicros(result.get(0)),
                    result.get(1) < 0 ? null : result.get(1));
        } catch (DataAccessException e) {
            return requested;
        }
    }

    static String keyOf(String keyId, SessionId sessionId) {
        return "sess:" + keyId + ":" + sessionId.value();
    }

    private static String capOf(Long cap) {
        return cap == null ? UNCAPPED : String.valueOf(cap);
    }

    private static long toMicros(BigDecimal usd, RoundingMode rounding) {
        return usd.setScale(MICROS_SCALE, rounding).movePointRight(MICROS_SCALE).longValueExact();
    }

    private static BigDecimal fromMicros(long micros) {
        return BigDecimal.valueOf(micros, MICROS_SCALE);
    }
}
