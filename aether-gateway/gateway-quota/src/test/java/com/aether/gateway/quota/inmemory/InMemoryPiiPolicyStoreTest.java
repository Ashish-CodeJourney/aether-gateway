package com.aether.gateway.quota.inmemory;

import com.aether.gateway.quota.PiiPolicyStoreContract;

import java.time.Instant;
import java.time.InstantSource;

class InMemoryPiiPolicyStoreTest extends PiiPolicyStoreContract {

    private final InMemoryApiKeyStore store = new InMemoryApiKeyStore(InstantSource.fixed(Instant.parse("2026-11-01T00:00:00Z")));

    @Override
    protected PiiPolicyStore store() {
        return new PiiPolicyStore(store, store, store);
    }
}
