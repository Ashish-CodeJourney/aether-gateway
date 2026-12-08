package com.aether.gateway.quota.inmemory;

import com.aether.gateway.quota.McpAccessStoreContract;

import java.time.Instant;
import java.time.InstantSource;

class InMemoryMcpAccessStoreTest extends McpAccessStoreContract {

    private final InMemoryApiKeyStore store = new InMemoryApiKeyStore(InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z")));

    @Override
    protected McpAccessStore store() {
        return new McpAccessStore(store, store);
    }
}
