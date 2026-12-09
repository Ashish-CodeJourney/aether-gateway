package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.IpAllowlistStorePort;
import com.aether.gateway.quota.IpAllowlistStoreContract;

import java.util.UUID;

class InMemoryIpAllowlistStoreTest extends IpAllowlistStoreContract {

    private final InMemoryIpAllowlistStore store = new InMemoryIpAllowlistStore();

    @Override
    protected IpAllowlistStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return UUID.randomUUID().toString();
    }
}
