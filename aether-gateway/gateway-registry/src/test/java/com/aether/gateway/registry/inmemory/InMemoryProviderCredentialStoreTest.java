package com.aether.gateway.registry.inmemory;

import com.aether.gateway.core.port.ProviderCredentialStorePort;
import com.aether.gateway.registry.ProviderCredentialStoreContract;

class InMemoryProviderCredentialStoreTest extends ProviderCredentialStoreContract {

    private final InMemoryProviderCredentialStore store = new InMemoryProviderCredentialStore();

    @Override
    protected ProviderCredentialStorePort store() {
        return store;
    }
}
