package com.aether.gateway.testkit.spring;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What belongs to the test that is running on one application context.
 * Beans outlive tests, so they hold this instead of a test's state. It is
 * reached from whatever thread the application works on, which is why it
 * is tied to the context and not to a thread.
 */
final class CurrentTest<T> {

    private final String calls;
    private final AtomicReference<T> current = new AtomicReference<>();

    CurrentTest(String calls) {
        this.calls = calls;
    }

    T get() {
        T running = current.get();
        if (running == null) {
            throw new IllegalStateException(calls + " while no test was running on this application context. "
                    + "Only a call made during a test can be answered: do not call a model while the application starts, "
                    + "and let background work finish before the test ends.");
        }
        return running;
    }

    Optional<T> running() {
        return Optional.ofNullable(current.get());
    }

    void begin(T test) {
        if (!current.compareAndSet(null, test)) {
            throw new IllegalStateException("Two tests run on the same application context at the same time, and each would see the other's calls. "
                    + "Tests of one context take turns when JUnit runs them; start them all in the same JUnit run.");
        }
    }

    void end(T test) {
        current.compareAndSet(test, null);
    }
}
