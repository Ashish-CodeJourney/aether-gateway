package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * A stream read to its end: the chunks that arrived, and the error that
 * ended it if it did not complete.
 */
public record StreamResult(List<StreamChunk> chunks, Optional<Throwable> error, Optional<StreamAttribution> attribution) {

    private static final long SAFETY_TIMEOUT_SECONDS = 30;

    public StreamResult {
        chunks = List.copyOf(chunks);
    }

    /**
     * Subscribes to the stream and waits for it to end. An
     * {@link UnmatchedRequestError} that ended the stream is rethrown, so
     * a request no mock was scripted for fails the test here.
     */
    public static StreamResult of(Flow.Publisher<StreamChunk> stream) {
        List<StreamChunk> received = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch ended = new CountDownLatch(1);
        stream.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(StreamChunk chunk) {
                received.add(chunk);
            }

            @Override
            public void onError(Throwable throwable) {
                failure.set(throwable);
                ended.countDown();
            }

            @Override
            public void onComplete() {
                ended.countDown();
            }
        });
        awaitEnd(ended);
        if (failure.get() instanceof UnmatchedRequestError unmatched) {
            throw unmatched;
        }
        Optional<StreamAttribution> attribution = stream instanceof AttributedStream attributed
                ? attributed.attribution()
                : Optional.empty();
        return new StreamResult(received, Optional.ofNullable(failure.get()), attribution);
    }

    private static void awaitEnd(CountDownLatch ended) {
        try {
            if (!ended.await(SAFETY_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("The stream neither completed nor failed within " + SAFETY_TIMEOUT_SECONDS + " seconds");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for the stream to end", interrupted);
        }
    }

    /** True when the stream ended normally. */
    public boolean completed() {
        return error.isEmpty();
    }

    /** The text of every chunk, joined. */
    public String text() {
        return chunks.stream().map(StreamChunk::deltaContent).collect(Collectors.joining());
    }

    /** The usage the provider reported for the stream, if it reported one. */
    public Optional<Usage> usage() {
        return chunks.stream().map(StreamChunk::usage).filter(Objects::nonNull).reduce((first, later) -> later);
    }

    /** The finish reason of the stream, if a chunk carried one. */
    public Optional<String> finishReason() {
        return chunks.stream().map(StreamChunk::finishReason).filter(Objects::nonNull).reduce((first, later) -> later);
    }

    /** The parameters the request set and the provider that answered has no equivalent for. */
    public Set<RequestParameter> ignoredParameters() {
        return attribution.map(StreamAttribution::ignoredParameters).orElse(Set.of());
    }

    /** The upstream model the serving provider was called with, which prices are listed by, when the stream came through a gateway. */
    public Optional<String> servedModel() {
        return attribution.map(StreamAttribution::servedModel);
    }

    /** The provider that served the stream, when it came through a gateway and one did. */
    public Optional<String> servedBy() {
        return attribution.map(StreamAttribution::servedByProvider);
    }
}
