package com.aether.gateway.observability.context;

import com.aether.gateway.core.port.CallerContextCarrier;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/**
 * Carries OpenTelemetry's current context, which holds the current span
 * of its SDK and of its Java agent. Does nothing in an application
 * without the OpenTelemetry API.
 *
 * <p>Restored after {@link MicrometerContextCarrier}. Micrometer Tracing
 * keeps its current span in OpenTelemetry's context, and bringing an
 * observation back makes the span of that observation current. The
 * caller may have made another span current inside the observation; only
 * the OpenTelemetry context itself knows of that one.
 */
public final class OpenTelemetryContextCarrier implements CallerContextCarrier {

    private final CallerContextCarrier carrier = isPresent() ? new Present() : () -> () -> () -> { };

    @Override
    public Captured capture() {
        return carrier.capture();
    }

    @Override
    public int order() {
        return 100;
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
