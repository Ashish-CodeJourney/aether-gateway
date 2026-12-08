package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.PayloadLimitsStorePort;
import com.aether.gateway.quota.PayloadLimitsStoreContract;

import java.util.UUID;

class InMemoryPayloadLimitsStoreTest extends PayloadLimitsStoreContract {

    private final InMemoryPayloadLimitsStore store = new InMemoryPayloadLimitsStore();

    @Override
    protected PayloadLimitsStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return UUID.randomUUID().toString();
    }
}
