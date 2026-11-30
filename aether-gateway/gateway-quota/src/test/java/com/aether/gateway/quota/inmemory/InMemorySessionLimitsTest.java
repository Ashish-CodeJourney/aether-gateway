package com.aether.gateway.quota.inmemory;

import com.aether.gateway.core.port.SessionLimitsPort;
import com.aether.gateway.quota.SessionLimitsContract;

import java.util.UUID;

class InMemorySessionLimitsTest extends SessionLimitsContract {

    private final InMemorySessionLimits store = new InMemorySessionLimits();

    @Override
    protected SessionLimitsPort limits() {
        return store;
    }

    @Override
    protected String existingKeyId() {
        return UUID.randomUUID().toString();
    }
}
