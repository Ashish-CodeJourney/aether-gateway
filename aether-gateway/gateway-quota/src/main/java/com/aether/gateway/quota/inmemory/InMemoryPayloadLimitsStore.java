package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsStorePort;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryPayloadLimitsStore implements PayloadLimitsStorePort {

    private final Map<String, PayloadLimits> limitsByKey = new ConcurrentHashMap<>();

    @Override
    public Optional<PayloadLimits> find(String keyId) {
        return Optional.ofNullable(limitsByKey.get(keyId));
    }

    @Override
    public void save(String keyId, PayloadLimits limits) {
        limitsByKey.put(keyId, limits);
    }
}
