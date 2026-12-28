package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Reads a streamed answer: hands its text to a listener as it arrives and
 * returns, once the stream has ended, what the same call would have
 * returned without streaming.
 *
 * <pre>{@code
 * ProviderResponse response = StreamCollector.onText(System.out::print).collect(chatStream.stream(request));
 * }</pre>
 *
 * <p>The result is a {@link ProviderResponse.Completion}, with the whole
 * text, the tool calls put back together from their fragments, the finish
 * reason, the usage and who served it; or a {@link ProviderError} when
 * the stream failed. The listener keeps the text it was given before a
 * failure; tool calls that were cut short are dropped, so none is ever
 * run on half its arguments. A failure that is not a provider's, such as
 * a bug in an observer, is thrown.
 *
 * <p>Only the name a provider gives its model is not in a stream:
 * {@code response().model()} is the model the provider was called with.
 *
 * <p><strong>Threads.</strong> {@link #collect} blocks until the stream
 * has ended and calls the listener on the calling thread, so it may
 * block and may use thread-locals. {@link #collectAsync} returns at once
 * and calls the listener on whichever thread carries the stream: it must
 * not block there.
 *
 * <p><strong>Pace.</strong> The next chunk is asked for when the listener
 * returns. A slow listener slows the stream down, nothing piles up in
 * memory, and its time is not counted as the provider's silence.
 *
 * <p><strong>Stopping early.</strong> The provider call is cancelled when
 * the listener throws (the exception reaches the caller), when the time
 * set with {@link #within} is over, when the thread in {@code collect} is
 * interrupted, and when the future of {@code collectAsync} is cancelled.
 *
 * <p>A collector is immutable and can read any number of streams, also at
 * the same time; the listener is then called by all of them.
 */
public final class StreamCollector {

    private static final int CLIENT_CLOSED_REQUEST = 499;
    private static final int GATEWAY_TIMEOUT = 504;

    private final Consumer<String> listener;
    private final Optional<Duration> limit;

    private StreamCollector(Consumer<String> listener, Optional<Duration> limit) {
        this.listener = listener;
        this.limit = limit;
    }

    /** A collector that hands every piece of text to {@code listener}, in order and never empty. */
    public static StreamCollector onText(Consumer<String> listener) {
        return new StreamCollector(listener, Optional.empty());
    }

    /** A collector for when only the whole answer matters. */
    public static StreamCollector ignoringText() {
        return onText(piece -> { });
    }

    /**
     * Allows the stream this long, from being asked for to its end. One
     * that takes longer is cancelled, and the result is a
     * {@code stream_timeout} error. Unless set there is no limit of this
     * kind; the router's own, on the wait for the first chunk and on the
     * silence between two, hold either way.
     */
    public StreamCollector within(Duration wholeStream) {
        if (wholeStream == null || !wholeStream.isPositive()) {
            throw new IllegalArgumentException("The time allowed for a stream must be positive (got " + wholeStream + ")");
        }
        return new StreamCollector(listener, Optional.of(wholeStream));
    }

    /**
     * Reads the stream to its end, waiting for it.
     *
     * @return the answer, or the error the stream failed with. A thread that is interrupted while it waits
     *     gets a {@code request_cancelled} error and stays interrupted
     */
    public ProviderResponse collect(Flow.Publisher<StreamChunk> stream) {
        Mailbox mailbox = new Mailbox();
        StreamedAnswer answer = new StreamedAnswer();
        long startedAt = System.nanoTime();
        stream.subscribe(mailbox);
        try {
            while (true) {
                switch (mailbox.next(limit, startedAt)) {
                    case Signal.Next(StreamChunk chunk) -> {
                        accept(chunk, answer);
                        mailbox.requestNext();
                    }
                    case Signal.Completed() -> {
                        return answer.whole(AttributedStream.attributionOf(stream));
                    }
                    case Signal.Failed(Throwable failure) -> {
                        return errorOrThrow(failure, stream);
                    }
                    case Signal.OutOfTime() -> {
                        return outOfTime(stream);
                    }
                }
            }
        } catch (InterruptedException callerGone) {
            Thread.currentThread().interrupt();
            return error("request_cancelled", "The stream was cancelled: the thread reading it was interrupted",
                    CLIENT_CLOSED_REQUEST, false, stream);
        } finally {
            mailbox.cancelUnlessEnded();
        }
    }

    /**
     * Reads the stream without waiting for it. Cancelling the returned
     * future itself, not one derived from it, cancels the stream.
     *
     * @return completed with the answer or the provider's error, exceptionally with any other failure
     */
    public CompletableFuture<ProviderResponse> collectAsync(Flow.Publisher<StreamChunk> stream) {
        CompletableFuture<ProviderResponse> result = new CompletableFuture<>();
        Reader reader = new Reader(stream, result);
        result.whenComplete((response, failure) -> reader.cancelUnlessEnded());
        limit.ifPresent(allowed -> {
            CompletableFuture<Boolean> timer = new CompletableFuture<Boolean>().completeOnTimeout(true, allowed.toNanos(), TimeUnit.NANOSECONDS);
            timer.thenAcceptAsync(timeIsUp -> result.complete(outOfTime(stream)));
            result.whenComplete((response, failure) -> timer.cancel(false));
        });
        stream.subscribe(reader);
        return result;
    }

    private void accept(StreamChunk chunk, StreamedAnswer answer) {
        answer.add(chunk);
        if (chunk.deltaContent() != null && !chunk.deltaContent().isEmpty()) {
            listener.accept(chunk.deltaContent());
        }
    }

    private ProviderError outOfTime(Flow.Publisher<StreamChunk> stream) {
        return error("stream_timeout", "The stream had not ended after " + limit.orElseThrow() + " and was cancelled",
                GATEWAY_TIMEOUT, true, stream);
    }

    private static ProviderResponse errorOrThrow(Throwable failure, Flow.Publisher<StreamChunk> stream) {
        return switch (failure) {
            case ProviderStreamException provider ->
                    error(provider.errorCode(), provider.getMessage(), provider.httpStatus(), provider.retryable(), stream);
            case RuntimeException unchecked -> throw unchecked;
            case Error error -> throw error;
            default -> throw new IllegalStateException(failure);
        };
    }

    private static ProviderError error(String code, String message, int httpStatus, boolean retryable, Flow.Publisher<StreamChunk> stream) {
        return StreamedAnswer.error(code, message, httpStatus, retryable, AttributedStream.attributionOf(stream));
    }

    private sealed interface Signal {
        record Next(StreamChunk chunk) implements Signal {
        }

        record Completed() implements Signal {
        }

        record Failed(Throwable failure) implements Signal {
        }

        record OutOfTime() implements Signal {
        }
    }

    /** Holds on to the subscription, which may be cancelled before it has arrived. */
    private abstract static class Subscriber implements Flow.Subscriber<StreamChunk> {
        private Flow.Subscription subscription;
        private boolean cancelled;
        private volatile boolean ended;

        @Override
        public final void onSubscribe(Flow.Subscription arrived) {
            if (keep(arrived)) {
                arrived.request(1);
            } else {
                arrived.cancel();
            }
        }

        private synchronized boolean keep(Flow.Subscription arrived) {
            if (cancelled || subscription != null) {
                return false;
            }
            subscription = arrived;
            return true;
        }

        private synchronized Optional<Flow.Subscription> markCancelled() {
            cancelled = true;
            return Optional.ofNullable(subscription);
        }

        private synchronized Flow.Subscription subscription() {
            return subscription;
        }

        final void requestNext() {
            subscription().request(1);
        }

        final void markEnded() {
            ended = true;
        }

        final void cancelUnlessEnded() {
            if (!ended) {
                markCancelled().ifPresent(Flow.Subscription::cancel);
            }
        }
    }

    /** Carries the stream's signals over to the thread that waits for them. */
    private static final class Mailbox extends Subscriber {
        private final BlockingQueue<Signal> signals = new LinkedBlockingQueue<>();

        Signal next(Optional<Duration> limit, long startedAt) throws InterruptedException {
            if (limit.isEmpty()) {
                return signals.take();
            }
            long left = limit.get().toNanos() - (System.nanoTime() - startedAt);
            Signal signal = left > 0 ? signals.poll(left, TimeUnit.NANOSECONDS) : null;
            return signal == null ? new Signal.OutOfTime() : signal;
        }

        @Override
        public void onNext(StreamChunk chunk) {
            signals.add(new Signal.Next(chunk));
        }

        @Override
        public void onError(Throwable failure) {
            markEnded();
            signals.add(new Signal.Failed(failure));
        }

        @Override
        public void onComplete() {
            markEnded();
            signals.add(new Signal.Completed());
        }
    }

    /** Reads the stream on the threads that carry it. */
    private final class Reader extends Subscriber {
        private final Flow.Publisher<StreamChunk> stream;
        private final CompletableFuture<ProviderResponse> result;
        private final StreamedAnswer answer = new StreamedAnswer();

        private Reader(Flow.Publisher<StreamChunk> stream, CompletableFuture<ProviderResponse> result) {
            this.stream = stream;
            this.result = result;
        }

        @Override
        public void onNext(StreamChunk chunk) {
            if (result.isDone()) {
                return;
            }
            try {
                accept(chunk, answer);
            } catch (Throwable listenerFailed) {
                result.completeExceptionally(listenerFailed);
                return;
            }
            requestNext();
        }

        @Override
        public void onError(Throwable failure) {
            markEnded();
            settle(() -> errorOrThrow(failure, stream));
        }

        @Override
        public void onComplete() {
            markEnded();
            settle(() -> answer.whole(AttributedStream.attributionOf(stream)));
        }

        private void settle(Supplier<ProviderResponse> outcome) {
            try {
                result.complete(outcome.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        }
    }
}
