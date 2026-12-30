package com.aether.gateway.quota;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * Concurrency cap: each request in flight holds a slot with a deadline of
 * its own, one lease after it was acquired or last renewed. Backed by
 * concurrency_acquire.lua, concurrency_renew.lua and concurrency_release.lua.
 */
public class RedisConcurrencyCap {

    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(5);

    private final StringRedisTemplate redisTemplate;
    private final String leaseMillis;

    public RedisConcurrencyCap(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_LEASE);
    }

    /** {@code lease}: how long a slot is held unless it is renewed or released. */
    public RedisConcurrencyCap(StringRedisTemplate redisTemplate, Duration lease) {
        this.redisTemplate = redisTemplate;
        this.leaseMillis = String.valueOf(lease.toMillis());
    }

    public boolean tryAcquire(String keyId, int cap, String requestId) {
        Long result = redisTemplate.execute(
                LuaScripts.CONCURRENCY_ACQUIRE,
                List.of(slotsKey(keyId), olderSlotsKey(keyId)),
                String.valueOf(cap),
                requestId,
                leaseMillis);
        return result != null && result == 1L;
    }

    /** Keeps the slot of a request that is still running for another lease. */
    public void renew(String keyId, String requestId) {
        renewAll(keyId, List.of(requestId));
    }

    /** {@link #renew} for many requests of one key, in one round trip. */
    public void renewAll(String keyId, Collection<String> requestIds) {
        Object[] leaseAndRequests = Stream.concat(Stream.of(leaseMillis), requestIds.stream()).toArray();
        redisTemplate.execute(LuaScripts.CONCURRENCY_RENEW, List.of(slotsKey(keyId)), leaseAndRequests);
    }

    public void release(String keyId, String requestId) {
        redisTemplate.execute(LuaScripts.CONCURRENCY_RELEASE, List.of(slotsKey(keyId)), requestId);
    }

    private static String slotsKey(String keyId) {
        return "q:slots:{" + olderSlotsKey(keyId) + "}";
    }

    /** Where gateways up to 1.6 keep their slots; the newer key carries its name as hash tag, so that both are in one slot of a cluster. */
    private static String olderSlotsKey(String keyId) {
        return "q:conc:" + keyId;
    }
}
