package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyState;
import com.aether.gateway.core.port.SpendAnomalyStorePort;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemorySpendAnomalyStore implements SpendAnomalyStorePort {

    private final Map<String, SpendAnomalyState> stateByKey = new ConcurrentHashMap<>();

    @Override
    public Optional<SpendAnomalyState> find(String keyId) {
        return Optional.ofNullable(stateByKey.get(keyId));
    }

    @Override
    public void configure(String keyId, SpendAnomalySettings settings) {
        stateByKey.merge(keyId, SpendAnomalyState.of(settings), (existing, fresh) -> existing.withSettings(settings));
    }

    @Override
    public void remove(String keyId) {
        stateByKey.remove(keyId);
    }

    @Override
    public void recordAlert(String keyId, Instant at, boolean pause) {
        stateByKey.computeIfPresent(keyId, (key, state) -> state.alerted(at, pause));
    }

    @Override
    public void unpause(String keyId, Instant at) {
        stateByKey.computeIfPresent(keyId, (key, state) -> state.unpaused(at));
    }
}
