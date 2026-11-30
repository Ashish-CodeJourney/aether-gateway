package com.aether.gateway.proxy.web;

import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.quota.inmemory.InMemorySessionGuard;
import com.aether.gateway.quota.inmemory.InMemorySessionLimits;

import java.time.InstantSource;

import static org.mockito.Mockito.mock;

public final class TestSessionGates {

    private TestSessionGates() {
    }

    public static SessionGate unguarded() {
        return new SessionGate(
                new InMemorySessionGuard(InstantSource.system()), new InMemorySessionLimits(),
                new ToolArgumentsCanonicalizer(), mock(MetricsPort.class), 0);
    }
}
