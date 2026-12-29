package com.aether.gateway.observability.context;

import com.aether.gateway.core.port.CallerContextCarrier;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * Carries OpenTelemetry's current context, which holds the current span
 * of its SDK and of its Java agent. Does nothing in an application
 * without the OpenTelemetry API.
 */
public final class OpenTelemetryContextCarrier implements CallerContextCarrier {

    private final CallerContextCarrier carrier = isPresent() ? new Present() : () -> () -> () -> { };

    @Override
    public Captured capture() {
        return carrier.capture();
    }

    private static boolean isPresent() {
        try {
            Class.forName("io.opentelemetry.context.Context", false, OpenTelemetryContextCarrier.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }

    /** The only class that refers to OpenTelemetry, so that it is loaded only where that is there. */
    private static final class Present implements CallerContextCarrier {

        @Override
        public Captured capture() {
            Context context = Context.current();
            return () -> {
                Scope scope = context.makeCurrent();
                return scope::close;
            };
        }
    }
}
