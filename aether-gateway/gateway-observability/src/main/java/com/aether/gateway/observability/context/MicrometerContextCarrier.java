package com.aether.gateway.observability.context;

import com.aether.gateway.core.port.CallerContextCarrier;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;

/**
 * Carries every thread-local that Micrometer's context propagation knows
 * of: the current observation, and with it the current span of Micrometer
 * Tracing, and whatever else an application has registered an accessor
 * for.
 */
public final class MicrometerContextCarrier implements CallerContextCarrier {

    private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();

    @Override
    public Captured capture() {
        ContextSnapshot snapshot = snapshots.captureAll();
        return () -> {
            ContextSnapshot.Scope scope = snapshot.setThreadLocals();
            return scope::close;
        };
    }
}
