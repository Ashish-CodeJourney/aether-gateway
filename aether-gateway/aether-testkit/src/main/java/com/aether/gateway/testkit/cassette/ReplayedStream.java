package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.testkit.VirtualClock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A recorded stream played back: a cold, synchronous publisher that
 * honours demand and cancellation and ends the way the recording did.
 * Recorded delays are spent on a virtual clock when one is given, never
 * by sleeping.
 */
final class ReplayedStream implements Flow.Publisher<StreamChunk> {

    private final RecordedInteraction.Stream recorded;
    private final Optional<VirtualClock> clock;
    private final Optional<Throwable> failure;

    ReplayedStream(RecordedInteraction.Stream recorded, Optional<VirtualClock> clock) {
        this(recorded, clock, Optional.empty());
    }

    /** Ends with {@code failure} instead of what the recording can tell of it. */
    ReplayedStream(RecordedInteraction.Stream recorded, Optional<VirtualClock> clock, Optional<Throwable> failure) {
        this.recorded = recorded;
        this.clock = clock;
        this.failure = failure;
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
        private boolean ended;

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
            List<StreamChunk> chunks = recorded.chunks();
            while (!cancelled && !ended) {
                if (delivered == chunks.size()) {
                    end();
                    return;
                }
                if (demand.get() == 0) {
                    return;
                }
                demand.getAndUpdate(current -> current == Long.MAX_VALUE ? current : current - 1);
                if (!recorded.chunkDelays().isEmpty()) {
                    Duration delay = recorded.chunkDelays().get(delivered);
                    clock.ifPresent(virtual -> virtual.advance(delay));
                }
                subscriber.onNext(chunks.get(delivered++));
            }
        }

        private void end() {
            ended = true;
            if (failure.isPresent()) {
                subscriber.onError(failure.get());
                return;
            }
            switch (recorded.end()) {
                case StreamEnd.Completed completed -> subscriber.onComplete();
                case StreamEnd.Cancelled stoppedByTheCaller -> subscriber.onComplete();
                case StreamEnd.ProviderFailure failure -> subscriber.onError(
                        new ProviderStreamException(failure.status(), failure.code(), failure.message(), failure.retryable()));
                case StreamEnd.OtherFailure failure -> subscriber.onError(new ReplayedStreamException(failure.exception(), failure.message()));
            }
        }
    }
}
