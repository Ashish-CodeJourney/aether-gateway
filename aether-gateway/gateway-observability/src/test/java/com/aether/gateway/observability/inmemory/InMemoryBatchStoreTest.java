package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.port.BatchStorePort;
import com.aether.gateway.observability.BatchStoreContract;

class InMemoryBatchStoreTest extends BatchStoreContract {

    private final InMemoryBatchStore store = new InMemoryBatchStore();

    @Override
    protected BatchStorePort store() {
        return store;
    }
}
