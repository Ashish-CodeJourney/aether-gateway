package com.aether.gateway.quota.internal;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The concurrency slots of one key, each held until its deadline. Every
 * deadline is one lease from now, so the slots stay in the order in which
 * they run out and only those that have are looked at: no operation costs
 * more with more slots held. Not thread-safe; guarded by the owner.
 */
final class Slots {

    private final Map<String, Instant> deadlines = new LinkedHashMap<>();

    void freeExpiredAt(Instant now) {
        var oldestFirst = deadlines.values().iterator();
        while (oldestFirst.hasNext() && !oldestFirst.next().isAfter(now)) {
            oldestFirst.remove();
        }
    }

    boolean admits(String requestId, int limit) {
        return deadlines.containsKey(requestId) || deadlines.size() < limit;
    }

    void holdUntil(String requestId, Instant deadline) {
        deadlines.remove(requestId);
        deadlines.put(requestId, deadline);
    }

    void renewUntil(String requestId, Instant deadline) {
        if (deadlines.containsKey(requestId)) {
            holdUntil(requestId, deadline);
        }
    }

    void free(String requestId) {
        deadlines.remove(requestId);
    }
}
