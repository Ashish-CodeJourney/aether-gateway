package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Wraps any {@link ProviderAdapter} and files every exchange with it in
 * the gateway's log, without changing what the router sees. It does not
 * care whether the adapter is a {@link MockLlm} or a real provider, which
 * is what recording real exchanges will build on.
 */
final class RecordingAdapter implements ProviderAdapter, BuiltByItsFirstCall {

    private final ProviderAdapter delegate;
    private final CallRecorder recorder;
    private final VirtualClock clock;
    private final boolean simulated;

    RecordingAdapter(ProviderAdapter delegate, CallRecorder recorder, VirtualClock clock) {
        this.delegate = delegate;
        this.recorder = recorder;
        this.clock = clock;
        this.simulated = delegate instanceof MockLlm || (delegate instanceof SimulatedProvider provider && provider.simulated());
    }

    @Override
    public boolean isYetToBeBuilt() {
        return BuiltByItsFirstCall.isYetToBeBuilt(delegate);
    }

    @Override
    public String providerName() {
        return delegate.providerName();
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return delegate.ignoredParameters(request);
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        Consumer<Function<Integer, ProviderInteraction>> file = recorder.exchangeStarted();
        Instant startedAt = clock.instant();
        ProviderResponse response = delegate.invoke(request);
        file.accept(id -> new ProviderInteraction.Chat(id, providerName(), request, response, since(startedAt), simulated));
        return response;
    }

    @Override
    public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        Consumer<Function<Integer, ProviderInteraction>> file = recorder.exchangeStarted();
        Instant startedAt = clock.instant();
        Flow.Publisher<StreamChunk> upstream = delegate.invokeStreaming(request);
        return subscriber -> {
            List<StreamChunk> chunks = new CopyOnWriteArrayList<>();
            AtomicBoolean filed = new AtomicBoolean();
            Consumer<StreamEnd> ended = end -> {
                if (filed.compareAndSet(false, true)) {
                    file.accept(id -> new ProviderInteraction.Stream(
                            id, providerName(), request, chunks, end.error(), end.cancelled(), since(startedAt), simulated));
                }
            };
            upstream.subscribe(new Flow.Subscriber<>() {
                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    subscriber.onSubscribe(new Flow.Subscription() {
                        @Override
                        public void request(long count) {
                            subscription.request(count);
                        }

                        @Override
                        public void cancel() {
                            ended.accept(new StreamEnd(Optional.empty(), chunks.stream().noneMatch(StreamChunk::last)));
                            subscription.cancel();
                        }
                    });
                }

                @Override
                public void onNext(StreamChunk chunk) {
                    chunks.add(chunk);
                    subscriber.onNext(chunk);
                }

                @Override
                public void onError(Throwable failure) {
                    ended.accept(new StreamEnd(Optional.of(failure), false));
                    subscriber.onError(failure);
                }

                @Override
                public void onComplete() {
                    ended.accept(new StreamEnd(Optional.empty(), false));
                    subscriber.onComplete();
                }
            });
        };
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        Consumer<Function<Integer, ProviderInteraction>> file = recorder.exchangeStarted();
        Instant startedAt = clock.instant();
        EmbeddingOutcome outcome = delegate.embed(request);
        file.accept(id -> new ProviderInteraction.Embedding(id, providerName(), request, outcome, since(startedAt), simulated));
        return outcome;
    }

    @Override
    public OptionalInt countInputTokens(ChatCompletionRequest request) {
        return delegate.countInputTokens(request);
    }

    @Override
    public Optional<BatchCapability> batches() {
        return delegate.batches();
    }

    @Override
    public Optional<BatchCapability> batches(String apiKeyId) {
        return delegate.batches(apiKeyId);
    }

    @Override
    public boolean usesKeyOfCaller(String apiKeyId) {
        return delegate.usesKeyOfCaller(apiKeyId);
    }

    private Duration since(Instant startedAt) {
        return Duration.between(startedAt, clock.instant());
    }

    private record StreamEnd(Optional<Throwable> error, boolean cancelled) {
    }
}
