package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.util.concurrent.Flow;

/**
 * The streaming side of {@link UpstreamFailures}: every failure of an
 * upstream stream reaches the router as a {@link ProviderStreamException}
 * with the status, code and retryability a non-streaming call would give
 * the same failure.
 */
public final class StreamFailures {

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
     * too: the provider answered 200 and then said nothing.
     */
    public static Flow.Publisher<ProviderResponse.StreamChunk> publish(Flux<ProviderResponse.StreamChunk> chunks) {
        return JdkFlowAdapter.publisherToFlowPublisher(chunks
                .switchIfEmpty(Flux.error(() -> UpstreamFailures.unusable("The provider ended the stream without sending anything")))
                .onErrorMap(StreamFailures::translate));
    }
}
