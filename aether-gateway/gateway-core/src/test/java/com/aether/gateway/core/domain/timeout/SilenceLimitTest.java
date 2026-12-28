package com.aether.gateway.core.domain.timeout;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A stream is cut when its source says nothing for too long, and only
 * then: time in which the subscriber has not asked for anything, or is
 * busy with what it was given, is not the source's silence.
 */
class SilenceLimitTest {

    private static final Duration LIMIT = Duration.ofMillis(150);
    private static final Duration LONGER_THAN_THE_LIMIT = LIMIT.multipliedBy(3);
    private static final Duration NEVER_IN_A_TEST = Duration.ofMinutes(10);

    private static final IllegalStateException NOT_STARTED = new IllegalStateException("did not start");
    private static final IllegalStateException WENT_SILENT = new IllegalStateException("went silent");

    /** A source the test drives by hand. */
    private static final class Source implements Flow.Publisher<String> {
        private final AtomicReference<Flow.Subscriber<? super String>> subscriber = new AtomicReference<>();
        private final AtomicLong requested = new AtomicLong();
        private final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public void subscribe(Flow.Subscriber<? super String> downstream) {
            subscriber.set(downstream);
            downstream.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                    requested.addAndGet(n);
                }

                @Override
                public void cancel() {
                    cancelled.set(true);
                }
            });
        }

        void send(String item) {
            subscriber.get().onNext(item);
        }

        void complete() {
            subscriber.get().onComplete();
        }

        void fail(Throwable failure) {
            subscriber.get().onError(failure);
        }
    }

    /** A subscriber that asks only when the test tells it to. */
    private static final class Reader implements Flow.Subscriber<String> {
        private final List<String> items = new CopyOnWriteArrayList<>();
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private final AtomicBoolean completed = new AtomicBoolean();
        private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        private volatile Duration busyWithEachItem = Duration.ZERO;

        @Override
        public void onSubscribe(Flow.Subscription upstream) {
            subscription.set(upstream);
        }

        @Override
        public void onNext(String item) {
            items.add(item);
            try {
                Thread.sleep(busyWithEachItem);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void onError(Throwable failure) {
            error.set(failure);
        }

        @Override
        public void onComplete() {
            completed.set(true);
        }

        void ask(long items) {
            subscription.get().request(items);
        }
    }

    private static Reader reading(Source source, Duration first, Duration idle) {
        Reader reader = new Reader();
        SilenceLimit.on(source, first, idle, () -> NOT_STARTED, () -> WENT_SILENT).subscribe(reader);
        return reader;
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    @Test
    void aSourceThatSendsNothingWhileItIsAskedIsCutAtTheLimitOnItsFirstItem() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, NEVER_IN_A_TEST);

        reader.ask(1);

        await("the stream is ended", () -> reader.error.get() != null);
        assertThat(reader.error.get()).isSameAs(NOT_STARTED);
        assertThat(source.cancelled).isTrue();
    }

    @Test
    void aSourceThatGoesSilentAfterAnItemWhileMoreIsAskedIsCutAtTheIdleLimit() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, NEVER_IN_A_TEST, LIMIT);
        reader.ask(5);

        source.send("one");

        await("the stream is ended", () -> reader.error.get() != null);
        assertThat(reader.error.get()).isSameAs(WENT_SILENT);
        assertThat(reader.items).containsExactly("one");
        assertThat(source.cancelled).isTrue();
    }

    @Test
    void aSubscriberThatHasNotAskedForAnythingIsNotASourceThatDidNotStart() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);

        Thread.sleep(LONGER_THAN_THE_LIMIT);
        reader.ask(1);
        source.send("one");

        assertThat(reader.error.get()).isNull();
        assertThat(reader.items).containsExactly("one");
        assertThat(source.cancelled).isFalse();
    }

    @Test
    void aSubscriberThatStopsAskingIsNotASourceThatWentSilent() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.ask(1);
        source.send("one");

        Thread.sleep(LONGER_THAN_THE_LIMIT);

        assertThat(reader.error.get()).isNull();
        assertThat(source.cancelled).isFalse();
        reader.ask(1);
        source.send("two");
        source.complete();
        assertThat(reader.items).containsExactly("one", "two");
        assertThat(reader.completed).isTrue();
    }

    @Test
    void askingAgainStartsTheClockAgain() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.ask(1);
        source.send("one");
        Thread.sleep(LONGER_THAN_THE_LIMIT);

        reader.ask(1);

        await("the stream is ended", () -> reader.error.get() != null);
        assertThat(reader.error.get()).isSameAs(WENT_SILENT);
    }

    @Test
    void theTimeASubscriberSpendsOnAnItemIsNotTheSourcesSilence() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.busyWithEachItem = LONGER_THAN_THE_LIMIT;
        reader.ask(Long.MAX_VALUE);

        source.send("one");
        Throwable afterTheFirst = reader.error.get();
        reader.busyWithEachItem = Duration.ZERO;
        source.send("two");
        source.complete();

        assertThat(afterTheFirst).isNull();
        assertThat(reader.items).containsExactly("one", "two");
        assertThat(reader.completed).isTrue();
    }

    @Test
    void aSourceThatKeepsSendingInTimeIsLeftAloneAndNothingFiresAfterItEnds() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.ask(Long.MAX_VALUE);

        for (int item = 0; item < 6; item++) {
            Thread.sleep(LIMIT.dividedBy(3));
            source.send("item " + item);
        }
        source.complete();
        Thread.sleep(LONGER_THAN_THE_LIMIT);

        assertThat(reader.items).hasSize(6);
        assertThat(reader.completed).isTrue();
        assertThat(reader.error.get()).isNull();
        assertThat(source.cancelled).isFalse();
    }

    @Test
    void aSourcesOwnFailureIsPassedOnAndNothingFiresAfterIt() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.ask(1);
        IllegalArgumentException itsOwn = new IllegalArgumentException("the source failed");

        source.fail(itsOwn);
        Thread.sleep(LONGER_THAN_THE_LIMIT);

        assertThat(reader.error.get()).isSameAs(itsOwn);
    }

    @Test
    void aSubscriberThatCancelsCancelsTheSourceAndIsToldNothingMore() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, LIMIT);
        reader.ask(1);

        reader.subscription.get().cancel();
        Thread.sleep(LONGER_THAN_THE_LIMIT);

        assertThat(source.cancelled).isTrue();
        assertThat(reader.error.get()).isNull();
    }

    @Test
    void whatTheSubscriberAsksForIsAskedOfTheSource() {
        Source source = new Source();
        Reader reader = reading(source, NEVER_IN_A_TEST, NEVER_IN_A_TEST);

        reader.ask(3);
        reader.ask(4);

        assertThat(source.requested).hasValue(7);
    }

    @Test
    void anItemThatArrivesAfterTheStreamWasCutIsNotPassedOn() throws InterruptedException {
        Source source = new Source();
        Reader reader = reading(source, LIMIT, NEVER_IN_A_TEST);
        reader.ask(1);
        await("the stream is ended", () -> reader.error.get() != null);

        source.send("too late");
        source.complete();

        assertThat(reader.items).isEmpty();
        assertThat(reader.completed).isFalse();
    }

    @Test
    void aSubscriberIsToldOfTheCutEvenWhenCancellingTheSourceFails() throws InterruptedException {
        Flow.Publisher<String> source = downstream -> downstream.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
                // says nothing
            }

            @Override
            public void cancel() {
                throw new IllegalStateException("cannot be cancelled");
            }
        });
        Reader reader = new Reader();
        SilenceLimit.on(source, LIMIT, NEVER_IN_A_TEST, () -> NOT_STARTED, () -> WENT_SILENT).subscribe(reader);

        reader.ask(1);

        await("the stream is ended", () -> reader.error.get() != null);
        assertThat(reader.error.get()).isSameAs(NOT_STARTED);
    }
}
