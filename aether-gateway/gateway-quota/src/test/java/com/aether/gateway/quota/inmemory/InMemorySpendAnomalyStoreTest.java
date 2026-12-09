package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.SpendAnomalyStorePort;
import com.aether.gateway.quota.SpendAnomalyStoreContract;

import java.util.UUID;

class InMemorySpendAnomalyStoreTest extends SpendAnomalyStoreContract {

    private final InMemorySpendAnomalyStore store = new InMemorySpendAnomalyStore();

    @Override
    protected SpendAnomalyStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return UUID.randomUUID().toString();
    }
}
