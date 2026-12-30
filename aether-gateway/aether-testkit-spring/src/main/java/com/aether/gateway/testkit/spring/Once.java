package com.aether.gateway.testkit.spring;

import java.util.function.Supplier;

/** A value made the first time it is asked for. If making it fails, the next caller tries again. */
final class Once<T> implements Supplier<T> {

    private final Supplier<T> maker;
    private T value;

    private Once(Supplier<T> maker) {
        this.maker = maker;
    }

    static <T> Supplier<T> of(Supplier<T> maker) {
        return new Once<>(maker);
    }

    @Override
    public synchronized T get() {
        if (value == null) {
            value = maker.get();
        }
        return value;
    }
}
