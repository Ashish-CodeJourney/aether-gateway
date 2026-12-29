package com.aether.gateway.core.domain.context;

import com.aether.gateway.core.port.CallerContextCarrier;
import com.aether.gateway.core.port.CallerContextCarrier.Captured;
import com.aether.gateway.core.port.CallerContextCarrier.Restored;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * What one request's thread knew about it, taken with every
 * {@link CallerContextCarrier} there is, to be known again wherever work
 * for that request is done. Immutable, so it can be handed to any thread.
 * With no carrier present it does nothing.
 */
public final class CallerContext {

    private static final System.Logger LOG = System.getLogger(CallerContext.class.getName());
    private static final AtomicBoolean FAILURE_REPORTED = new AtomicBoolean();
    private static final List<CallerContextCarrier> CARRIERS = installed();

    private final List<Captured> captured;

    private CallerContext(List<Captured> captured) {
        this.captured = captured;
    }

    /** What the current thread knows now. */
    public static CallerContext capture() {
        return capturedBy(CARRIERS);
    }

    static CallerContext capturedBy(List<CallerContextCarrier> carriers) {
        List<Captured> captured = new ArrayList<>(carriers.size());
        carriers.forEach(carrier -> unlessItFails(carrier::capture).ifPresent(captured::add));
        return new CallerContext(List.copyOf(captured));
    }

    /** Does this work, on the current thread, knowing what the caller's thread knew. */
    public <T> T get(Supplier<T> work) {
        Deque<Restored> restored = restore();
        try {
            return work.get();
        } finally {
            takeDown(restored);
        }
    }

    /** As {@link #get}, for work that may throw a checked exception. */
    public <T> T call(Callable<T> work) throws Exception {
        Deque<Restored> restored = restore();
        try {
            return work.call();
        } finally {
            takeDown(restored);
        }
    }

    private Deque<Restored> restore() {
        Deque<Restored> restored = new ArrayDeque<>(captured.size());
        captured.forEach(context -> unlessItFails(context::restore).ifPresent(restored::push));
        return restored;
    }

    private static void takeDown(Deque<Restored> restored) {
        restored.forEach(context -> unlessItFails(() -> {
            context.close();
            return null;
        }));
    }

    /**
     * {@code stream}, subscribed to in the caller's context whichever
     * thread subscribes. A stream starts its call when it is subscribed
     * to, so that is the moment the call takes its trace from.
     */
    public <T> Flow.Publisher<T> around(Flow.Publisher<T> stream) {
        return captured.isEmpty() ? stream : subscriber -> get(() -> {
            stream.subscribe(subscriber);
            return null;
        });
    }

    private static List<CallerContextCarrier> installed() {
        List<CallerContextCarrier> carriers = new ArrayList<>();
        try {
            ServiceLoader.load(CallerContextCarrier.class, CallerContext.class.getClassLoader()).stream()
                    .forEach(provider -> unlessItFails(provider::get).ifPresent(carriers::add));
        } catch (ServiceConfigurationError e) {
            report(e);
        }
        return inOrder(carriers);
    }

    static List<CallerContextCarrier> inOrder(List<CallerContextCarrier> carriers) {
        Map<CallerContextCarrier, Integer> orders = new IdentityHashMap<>();
        carriers.forEach(carrier -> orders.put(carrier, unlessItFails(carrier::order).orElse(0)));
        return carriers.stream().sorted(Comparator.comparing(orders::get)).toList();
    }

    /** A carrier usually speaks for an optional library, so a class that is missing is one of its failures. */
    private static <T> Optional<T> unlessItFails(Supplier<T> step) {
        try {
            return Optional.ofNullable(step.get());
        } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
            report(e);
            return Optional.empty();
        }
    }

    private static void report(Throwable failure) {
        LOG.log(FAILURE_REPORTED.compareAndSet(false, true) ? System.Logger.Level.WARNING : System.Logger.Level.DEBUG,
                "The caller's context could not be carried to the thread of an upstream call; the request is not affected,"
                        + " but its trace may be incomplete", failure);
    }
}
