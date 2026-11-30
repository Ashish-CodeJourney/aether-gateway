package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.port.SessionLimitsPort;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class InMemorySessionLimits implements SessionLimitsPort {

    private final Map<String, SessionLimits> limitsByKey = new ConcurrentHashMap<>();

    @Override
    public SessionLimits limitsFor(String keyId) {
        return limitsByKey.getOrDefault(keyId, SessionLimits.NONE);
    }

    @Override
    public void update(String keyId, SessionLimits limits) {
        limitsByKey.put(keyId, limits);
    }
}
