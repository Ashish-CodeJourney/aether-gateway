package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * A cold, synchronous stream of prepared chunks that honours subscriber
 * demand and cancellation, then completes or fails. Delays are spent on
 * the virtual clock as each chunk is delivered, never by sleeping. Each
 * subscriber gets its own replay.
 */
final class ScriptedStream implements Flow.Publisher<StreamChunk> {

    private final VirtualClock clock;
    private final List<StreamChunk> chunks;
    private final Duration beforeFirstChunk;
    private final Duration betweenChunks;
    private final Optional<Supplier<RuntimeException>> failure;
    private final Duration beforeFailure;

    ScriptedStream(VirtualClock clock, List<StreamChunk> chunks, Duration beforeFirstChunk, Duration betweenChunks,
                   Optional<Supplier<RuntimeException>> failure, Duration beforeFailure) {
        this.clock = clock;
        this.chunks = chunks;
        this.beforeFirstChunk = beforeFirstChunk;
        this.betweenChunks = betweenChunks;
        this.failure = failure;
        this.beforeFailure = beforeFailure;
    }

    @Override
    public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
        Delivery delivery = new Delivery(subscriber);
        subscriber.onSubscribe(delivery);
        delivery.drain();
    }

    private final class Delivery implements Flow.Subscription {
        private final Flow.Subscriber<? super StreamChunk> subscriber;
        private final AtomicLong demand = new AtomicLong();
        private final AtomicInteger draining = new AtomicInteger();
        private volatile boolean cancelled;
        private int delivered;
        private boolean terminated;

        private Delivery(Flow.Subscriber<? super StreamChunk> subscriber) {
            this.subscriber = subscriber;
        }

        @Override
        public void request(long count) {
            if (count <= 0) {
                cancelled = true;
                subscriber.onError(new IllegalArgumentException("a subscriber must request a positive number of chunks, got " + count));
                return;
            }
            demand.accumulateAndGet(count, (current, added) -> current + added < 0 ? Long.MAX_VALUE : current + added);
            drain();
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        private void drain() {
            if (draining.getAndIncrement() != 0) {
                return;
            }
            int pending = 1;
            while (pending != 0) {
                deliverWhatIsDue();
                pending = draining.addAndGet(-pending);
            }
        }

        private void deliverWhatIsDue() {
            while (!cancelled && !terminated) {
                if (delivered == chunks.size()) {
                    terminate();
                    return;
                }
                if (demand.get() == 0) {
                    return;
                }
                demand.getAndUpdate(current -> current == Long.MAX_VALUE ? current : current - 1);
                clock.advance(delivered == 0 ? beforeFirstChunk : betweenChunks);
                subscriber.onNext(chunks.get(delivered++));
            }
        }

        private void terminate() {
            terminated = true;
            if (failure.isEmpty()) {
                subscriber.onComplete();
                return;
            }
            clock.advance(beforeFailure);
            subscriber.onError(failure.get().get());
        }
    }
}
