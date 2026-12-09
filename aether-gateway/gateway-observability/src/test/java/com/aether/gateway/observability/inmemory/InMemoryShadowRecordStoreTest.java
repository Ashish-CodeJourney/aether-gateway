package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.port.ShadowRecordPort;
import com.aether.gateway.observability.ShadowRecordContract;

class InMemoryShadowRecordStoreTest extends ShadowRecordContract {

    private final InMemoryShadowRecordStore store = new InMemoryShadowRecordStore(1000);

    @Override
    protected ShadowRecordPort store() {
        return store;
    }
}
