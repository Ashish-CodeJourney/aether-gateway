package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The streaming side of {@link UpstreamFailures}: every failure of an
 * upstream stream reaches the router as a {@link ProviderStreamException}
 * with the status, code and retryability a non-streaming call would give
 * the same failure.
 */
public final class StreamFailures {

    private static final int CHUNKS_READ_AHEAD = 256;

    private StreamFailures() {
    }

    public static Throwable translate(Throwable failure) {
        return failure instanceof ProviderStreamException alreadyClassified
                ? alreadyClassified
                : UpstreamFailures.classify(failure).asStreamException();
    }

    /**
     * An adapter's chunks as the port's publisher, with its failures
     * classified. A stream that ends without a single chunk is a failure
     * too: the provider answered 200 and then said nothing. So is one
     * that ends without a last chunk: the connection closed cleanly, but
     * the provider never said the answer was complete.
     *
     * <p>A failure comes after everything that had arrived before it. The
     * decoders split what the connection delivers into several chunks,
     * and would pass a lost connection on ahead of those the reader has
     * not asked for yet, the last one among them. That holds for as many
     * chunks as are read ahead; a reader further behind loses the rest.
     */
    public static Flow.Publisher<ProviderResponse.StreamChunk> publish(Flux<ProviderResponse.StreamChunk> chunks) {
        return JdkFlowAdapter.publisherToFlowPublisher(failingUnlessComplete(chunks
                .switchIfEmpty(Flux.error(() -> UpstreamFailures.unusable("The provider ended the stream without sending anything"))))
                .onErrorMap(StreamFailures::translate)
                .publishOn(CallersThread.SCHEDULER, true, CHUNKS_READ_AHEAD));
    }

    private static Flux<ProviderResponse.StreamChunk> failingUnlessComplete(Flux<ProviderResponse.StreamChunk> chunks) {
        return Flux.defer(() -> {
            AtomicBoolean complete = new AtomicBoolean();
            return chunks
                    .doOnNext(chunk -> complete.compareAndSet(false, chunk.last()))
                    .concatWith(Flux.defer(() -> complete.get() ? Flux.empty() : Flux.error(UpstreamFailure.connectionLost(
                            "The provider's stream ended before the answer was complete").asStreamException())));
        });
    }
}
