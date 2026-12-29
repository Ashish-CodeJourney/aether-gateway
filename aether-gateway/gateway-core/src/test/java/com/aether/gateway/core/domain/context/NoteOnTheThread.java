package com.aether.gateway.core.domain.context;

import com.aether.gateway.core.port.CallerContextCarrier;

/** A thread-local such as a tracer's current span, with the carrier a tracing library would bring for it. */
public final class NoteOnTheThread implements CallerContextCarrier {

    private static final ThreadLocal<String> NOTE = new ThreadLocal<>();

    public static String current() {
        return NOTE.get();
    }

    public static void write(String note) {
        NOTE.set(note);
    }

    public static void erase() {
        NOTE.remove();
    }

    @Override
    public Captured capture() {
        String captured = NOTE.get();
        return () -> {
            String before = NOTE.get();
            NOTE.set(captured);
            return () -> NOTE.set(before);
        };
    }
}
