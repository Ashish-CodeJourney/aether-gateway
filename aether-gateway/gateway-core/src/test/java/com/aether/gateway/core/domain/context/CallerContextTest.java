package com.aether.gateway.core.domain.context;

import com.aether.gateway.core.port.CallerContextCarrier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a request's own thread knows is known on every thread that works for the request, and nowhere else. */
class CallerContextTest {

    @AfterEach
    void erase() {
        NoteOnTheThread.erase();
    }

    private static <T> T onAnotherThread(Supplier<T> work) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                result.complete(work.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    @Test
    void workOnAnotherThreadSeesWhatTheCallerKnewWhenItWasCapturedAndLeavesTheThreadAsItWas() throws Exception {
        NoteOnTheThread.write("request-1");
        CallerContext caller = CallerContext.capture();
        NoteOnTheThread.write("request-2");

        List<String> seen = onAnotherThread(() -> {
            NoteOnTheThread.write("its own");
            List<String> notes = new ArrayList<>();
            notes.add(caller.get(NoteOnTheThread::current));
            notes.add(NoteOnTheThread.current());
            return notes;
        });

        assertThat(seen).containsExactly("request-1", "its own");
    }

    @Test
    void aFailureOfTheWorkLeavesTheThreadAsItWasToo() throws Exception {
        NoteOnTheThread.write("request-1");
        CallerContext caller = CallerContext.capture();

        String afterwards = onAnotherThread(() -> {
            assertThatThrownBy(() -> caller.get(() -> {
                throw new IllegalStateException("work failed");
            })).hasMessage("work failed");
            return NoteOnTheThread.current();
        });

        assertThat(afterwards).isNull();
    }

    @Test
    void aStreamIsSubscribedToInTheCallersContextWhicheverThreadSubscribes() throws Exception {
        List<String> seen = new ArrayList<>();
        Flow.Publisher<String> source = subscriber -> seen.add(NoteOnTheThread.current());
        NoteOnTheThread.write("request-1");
        Flow.Publisher<String> carried = CallerContext.capture().around(source);

        onAnotherThread(() -> {
            carried.subscribe(null);
            return null;
        });

        assertThat(seen).containsExactly("request-1");
    }

    @Test
    void aCarrierThatFailsNeverFailsTheRequestAndDoesNotKeepOthersFromWorking() {
        NoteOnTheThread.write("request-1");
        CallerContextCarrier failsToCapture = () -> {
            throw new IllegalStateException("cannot capture");
        };
        CallerContextCarrier failsToRestore = () -> () -> {
            throw new NoClassDefFoundError("optional/Library");
        };
        CallerContextCarrier failsToClose = () -> () -> () -> {
            throw new IllegalStateException("cannot close");
        };
        CallerContext caller = CallerContext.capturedBy(
                List.of(failsToCapture, failsToRestore, failsToClose, new NoteOnTheThread(), failsToClose));
        NoteOnTheThread.write("request-2");

        assertThat(caller.get(NoteOnTheThread::current)).isEqualTo("request-1");
        assertThat(NoteOnTheThread.current()).isEqualTo("request-2");
    }

    @Test
    void contextsAreRestoredInOrderAndTakenDownInReverse() {
        List<String> events = new ArrayList<>();
        CallerContext caller = CallerContext.capturedBy(List.of(recording("outer", events), recording("inner", events)));

        caller.get(() -> events.add("work"));

        assertThat(events).containsExactly("restore outer", "restore inner", "work", "close inner", "close outer");
    }

    @Test
    void theCarrierWithTheHighestOrderIsRestoredLastWhateverOrderTheyWereFoundIn() {
        List<String> events = new ArrayList<>();
        CallerContextCarrier last = ordered(5, recording("last", events));
        CallerContextCarrier first = ordered(-5, recording("first", events));
        CallerContextCarrier unordered = recording("in between", events);
        CallerContextCarrier cannotSay = new CallerContextCarrier() {
            @Override
            public Captured capture() {
                return recording("cannot say", events).capture();
            }

            @Override
            public int order() {
                throw new IllegalStateException("no order");
            }
        };

        CallerContext.capturedBy(CallerContext.inOrder(List.of(last, unordered, cannotSay, first))).get(() -> events.add("work"));

        assertThat(events.subList(0, 5)).containsExactly("restore first", "restore in between", "restore cannot say", "restore last", "work");
    }

    private static CallerContextCarrier ordered(int order, CallerContextCarrier carrier) {
        return new CallerContextCarrier() {
            @Override
            public Captured capture() {
                return carrier.capture();
            }

            @Override
            public int order() {
                return order;
            }
        };
    }

    private static CallerContextCarrier recording(String name, List<String> events) {
        return () -> () -> {
            events.add("restore " + name);
            return () -> events.add("close " + name);
        };
    }
}
