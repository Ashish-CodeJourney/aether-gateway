package com.aether.gateway.quota;

import com.aether.gateway.core.port.SpendHistoryPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/**
 * Issue #116: per-key spend in two Redis hashes, shared by every replica and
 * kept across gateway restarts: {@code spend:<keyId>} holds fine buckets for
 * the detection window and {@code spend:<keyId>:coarse} holds coarse buckets
 * for the baseline, both updated by one Lua write. Each hash expires after
 * its retention with no spend, and old buckets are pruned whenever a new one
 * opens, so a hash holds at most a few hundred fields and a check reads a
 * few hundred at most, server-side, in one round trip.
 */
public class RedisSpendHistory implements SpendHistoryPort {

    private static final DefaultRedisScript<String> ADD = new DefaultRedisScript<>("""
            local function bump(key, field, cost, ttl, retention)
              local total = redis.call('HINCRBYFLOAT', key, field, cost)
              redis.call('EXPIRE', key, ttl)
              if tonumber(total) == tonumber(cost) then
                local cutoff = tonumber(field) - tonumber(retention)
                for _, f in ipairs(redis.call('HKEYS', key)) do
                  if tonumber(f) <= cutoff then redis.call('HDEL', key, f) end
                end
              end
            end
            bump(KEYS[1], ARGV[1], ARGV[3], ARGV[4], ARGV[5])
            bump(KEYS[2], ARGV[2], ARGV[3], ARGV[6], ARGV[7])
            return 'ok'
            """, String.class);

    private static final DefaultRedisScript<String> SUM = new DefaultRedisScript<>("""
            local entries = redis.call('HGETALL', KEYS[1])
            local from, to, total = tonumber(ARGV[1]), tonumber(ARGV[2]), 0
            for i = 1, #entries, 2 do
              local bucket = tonumber(entries[i])
              if bucket >= from and bucket <= to then total = total + tonumber(entries[i + 1]) end
            end
            return string.format('%.12f', total)
            """, String.class);

    private final StringRedisTemplate redis;
    private final long fineRetention;
    private final long coarseRetention;
    private final long fineTtlSeconds;
    private final long coarseTtlSeconds;

    public RedisSpendHistory(StringRedisTemplate redis, long fineRetention, long coarseRetention, Duration bucketWidth) {
        this.redis = redis;
        this.fineRetention = fineRetention;
        this.coarseRetention = coarseRetention;
        this.fineTtlSeconds = fineRetention * bucketWidth.toSeconds();
        this.coarseTtlSeconds = coarseRetention * COARSE_FACTOR * bucketWidth.toSeconds();
    }

    @Override
    public void add(String keyId, long bucket, BigDecimal costUsd) {
        redis.execute(ADD, List.of(fineKey(keyId), coarseKey(keyId)),
                Long.toString(bucket), Long.toString(Math.floorDiv(bucket, COARSE_FACTOR)), costUsd.toPlainString(),
                Long.toString(fineTtlSeconds), Long.toString(fineRetention),
                Long.toString(coarseTtlSeconds), Long.toString(coarseRetention));
    }

    @Override
    public BigDecimal sum(String keyId, long fromBucket, long toBucket) {
        return sumOf(fineKey(keyId), fromBucket, toBucket);
    }

    @Override
    public BigDecimal sumCoarse(String keyId, long fromCoarse, long toCoarse) {
        return sumOf(coarseKey(keyId), fromCoarse, toCoarse);
    }

    private BigDecimal sumOf(String key, long from, long to) {
        if (from > to) {
            return BigDecimal.ZERO;
        }
        String total = redis.execute(SUM, List.of(key), Long.toString(from), Long.toString(to));
        return total == null ? BigDecimal.ZERO : new BigDecimal(total);
    }

    private static String fineKey(String keyId) {
        return "spend:" + keyId;
    }

    private static String coarseKey(String keyId) {
        return "spend:" + keyId + ":coarse";
    }
}
