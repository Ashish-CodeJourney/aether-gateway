package com.aether.gateway.quota;

import com.aether.gateway.core.port.SpendHistoryPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/**
 * Issue #116: per-key spend buckets in one Redis hash per key
 * ({@code spend:<keyId>}, field = bucket index), shared by every replica and
 * kept across gateway restarts. The hash expires after the retention period
 * with no spend; buckets older than the retention are pruned whenever a new
 * bucket is opened, and summed server-side so a check is one round trip.
 */
public class RedisSpendHistory implements SpendHistoryPort {

    private static final DefaultRedisScript<String> ADD = new DefaultRedisScript<>("""
            local total = redis.call('HINCRBYFLOAT', KEYS[1], ARGV[1], ARGV[2])
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            if tonumber(total) == tonumber(ARGV[2]) then
              local cutoff = tonumber(ARGV[1]) - tonumber(ARGV[4])
              for _, field in ipairs(redis.call('HKEYS', KEYS[1])) do
                if tonumber(field) <= cutoff then redis.call('HDEL', KEYS[1], field) end
              end
            end
            return total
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
    private final long retentionBuckets;
    private final long ttlSeconds;

    public RedisSpendHistory(StringRedisTemplate redis, long retentionBuckets, Duration bucketWidth) {
        this.redis = redis;
        this.retentionBuckets = retentionBuckets;
        this.ttlSeconds = retentionBuckets * bucketWidth.toSeconds();
    }

    @Override
    public void add(String keyId, long bucket, BigDecimal costUsd) {
        redis.execute(ADD, List.of(key(keyId)), Long.toString(bucket), costUsd.toPlainString(),
                Long.toString(ttlSeconds), Long.toString(retentionBuckets));
    }

    @Override
    public BigDecimal sum(String keyId, long fromBucket, long toBucket) {
        if (fromBucket > toBucket) {
            return BigDecimal.ZERO;
        }
        String total = redis.execute(SUM, List.of(key(keyId)), Long.toString(fromBucket), Long.toString(toBucket));
        return total == null ? BigDecimal.ZERO : new BigDecimal(total);
    }

    private static String key(String keyId) {
        return "spend:" + keyId;
    }
}
