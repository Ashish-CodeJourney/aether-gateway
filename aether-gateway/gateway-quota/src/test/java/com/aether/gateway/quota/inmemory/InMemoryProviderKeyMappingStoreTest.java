package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import com.aether.gateway.quota.ProviderKeyMappingStoreContract;

import java.util.UUID;

class InMemoryProviderKeyMappingStoreTest extends ProviderKeyMappingStoreContract {

    private final InMemoryProviderKeyMappingStore store = new InMemoryProviderKeyMappingStore();

    @Override
    protected ProviderKeyMappingStorePort store() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return UUID.randomUUID().toString();
    }
}
