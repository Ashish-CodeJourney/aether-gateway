package com.aether.gateway.core.port;

/**
 * Carries what a request's thread knows about the request, such as a
 * tracer's current span, to the threads that work for the request. A call
 * to a provider does not run on the thread that asked for it, and what is
 * kept in thread-locals would otherwise stay behind: the span of the
 * upstream HTTP call would not belong to the request's trace.
 *
 * <p>Implementations are found with {@link java.util.ServiceLoader}, need
 * a public constructor without parameters, and are shared by all
 * requests. One that throws is passed over; it never fails a request.
 */
@FunctionalInterface
public interface CallerContextCarrier {

    /** Takes what the current thread, the caller's, knows now. */
    Captured capture();

    /**
     * Where this carrier stands among the others: contexts are restored
     * from the lowest order to the highest and taken down in reverse, so
     * where two carriers keep the same thread-local, the one with the
     * higher order decides what it holds. 0 by default.
     */
    default int order() {
        return 0;
    }

    /** What was taken. It may be restored more than once, on several threads at the same time. */
    @FunctionalInterface
    interface Captured {

        /** Makes the current thread know what the caller's did, until the result is closed on the same thread. */
        Restored restore();
    }

    /** Closing it leaves the thread as it was before. */
    @FunctionalInterface
    interface Restored extends AutoCloseable {

        @Override
        void close();
    }
}
