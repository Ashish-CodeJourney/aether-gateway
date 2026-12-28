package com.example.support;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.cost.CostEstimator;
import java.time.Duration;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Reads one streamed reply to its end on the calling thread. Text is handed
 * to the listener as it arrives; tool calls arrive in fragments and are put
 * back together here. A stream is a {@link Flow.Publisher}, so this is the
 * subscriber; its fields are only touched by the stream's signals, which
 * arrive one at a time, and read after the stream has ended.
 */
final class StreamedReply implements Flow.Subscriber<StreamChunk> {

    /** For a stream that did not come from Aether's router, as in a unit test. */
    private static final StreamAttribution NOT_ROUTED = new StreamAttribution("unknown", 0, List.of(), 0);

    private final Consumer<String> onText;
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private final StringBuilder text = new StringBuilder();
    private final SortedMap<Integer, ToolCallParts> toolCalls = new TreeMap<>();
    private Flow.Subscription subscription;
    private RuntimeException listenerFailure;

    private StreamedReply(Consumer<String> onText) {
        this.onText = onText;
    }

    static Turn read(Flow.Publisher<StreamChunk> stream, CostEstimator costs, Duration timeout, Consumer<String> onText) {
        StreamedReply reply = new StreamedReply(onText);
        stream.subscribe(reply);
        reply.awaitEnd(timeout);
        StreamAttribution served = AttributedStream.attributionOf(stream).orElse(NOT_ROUTED);
        return new Turn(
                reply.text.toString(),
                reply.toolCalls.values().stream().map(ToolCallParts::toToolCall).toList(),
                served.usage().orElse(null),
                served.servedByProvider(),
                served.servedModel(),
                costs.estimate(served));
    }

    @Override
    public void onSubscribe(Flow.Subscription newSubscription) {
        subscription = newSubscription;
        newSubscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(StreamChunk chunk) {
        chunk.toolCallDeltas().forEach(delta -> toolCalls.computeIfAbsent(delta.index(), index -> new ToolCallParts()).add(delta));
        if (chunk.deltaContent() == null || chunk.deltaContent().isEmpty()) {
            return;
        }
        text.append(chunk.deltaContent());
        try {
            onText.accept(chunk.deltaContent());
        } catch (RuntimeException e) {
            // Nobody is listening any more: cancelling stops the provider call, and the tokens it would have billed.
            subscription.cancel();
            listenerFailure = e;
            ended.completeExceptionally(e);
        }
    }

    @Override
    public void onError(Throwable failure) {
        ended.completeExceptionally(failure);
    }

    @Override
    public void onComplete() {
        ended.complete(null);
    }

    private void awaitEnd(Duration timeout) {
        try {
            ended.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            subscription.cancel();
            throw new AssistantUnavailableException("stream_timeout", "The stream gave no reply within " + timeout);
        } catch (InterruptedException e) {
            subscription.cancel();
            Thread.currentThread().interrupt();
            throw new AssistantUnavailableException("stream_interrupted", "Interrupted while reading the stream");
        } catch (ExecutionException e) {
            throw failureOf(e.getCause());
        }
    }

    private RuntimeException failureOf(Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause == listenerFailure) {
            return listenerFailure;
        }
        return cause instanceof ProviderStreamException provider
                ? new AssistantUnavailableException(provider.errorCode(), provider.getMessage())
                : new AssistantUnavailableException("stream_failed", String.valueOf(cause.getMessage()));
    }

    private static final class ToolCallParts {

        private String id;
        private String functionName;
        private final StringBuilder arguments = new StringBuilder();

        void add(ToolCallDelta delta) {
            id = delta.id() == null ? id : delta.id();
            functionName = delta.functionName() == null ? functionName : delta.functionName();
            if (delta.argumentsFragment() != null) {
                arguments.append(delta.argumentsFragment());
            }
        }

        ToolCall toToolCall() {
            return new ToolCall(id, "function", functionName, arguments.toString());
        }
    }
}
