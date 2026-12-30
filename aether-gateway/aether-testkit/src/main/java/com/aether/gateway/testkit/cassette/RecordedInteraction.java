package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.testkit.Operation;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One exchange held by a cassette: a request and what answered it, in the
 * gateway's own domain types and nothing provider-specific. It is the
 * storable counterpart of {@code ProviderInteraction} in the gateway's
 * log, with only what a file can hold: a stream's failure is data
 * ({@link StreamEnd}) instead of a {@code Throwable}, and there is no
 * id, because an interaction's place in the cassette identifies it.
 *
 * <p>Timings are {@link Duration#ZERO} (or an empty list) unless the
 * recording asked for them. {@code ignoredParameters} are those the
 * request set and the provider said it has no equivalent for; a
 * cassette older than format version 2 names none.
 */
public sealed interface RecordedInteraction
        permits RecordedInteraction.Chat, RecordedInteraction.Stream, RecordedInteraction.Embedding {

    /** The name the provider was registered under when this was recorded. */
    String provider();

    Operation operation();

    /** How long the provider took, when timings were recorded. */
    Duration latency();

    /**
     * {@code response} is a completion or a provider error, never a stream chunk.
     * {@code uncheckedOptions} are the values the model was asked with that
     * {@code request} cannot hold, such as a {@code maxTokens} of -1; it is
     * empty for a request that came through the gateway.
     */
    record Chat(String provider, ChatCompletionRequest request, ProviderResponse response, Duration latency, Set<RequestParameter> ignoredParameters,
                Map<String, Number> uncheckedOptions) implements RecordedInteraction {
        public Chat(String provider, ChatCompletionRequest request, ProviderResponse response, Duration latency, Set<RequestParameter> ignoredParameters) {
            this(provider, request, response, latency, ignoredParameters, Map.of());
        }

        public Chat(String provider, ChatCompletionRequest request, ProviderResponse response, Duration latency) {
            this(provider, request, response, latency, Set.of());
        }

        public Chat {
            ignoredParameters = Set.copyOf(ignoredParameters);
            uncheckedOptions = Map.copyOf(uncheckedOptions);
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(latency, "latency");
            if (!(response instanceof ProviderResponse.Completion) && !(response instanceof ProviderResponse.ProviderError)) {
                throw new IllegalArgumentException("a chat interaction holds a completion or a provider error, not " + response);
            }
        }

        @Override
        public Operation operation() {
            return Operation.CHAT;
        }
    }

    /** {@code chunkDelays} has the wait before each chunk, one entry per chunk, or is empty when timings were not recorded. {@code uncheckedOptions} as in {@link Chat}. */
    record Stream(String provider, ChatCompletionRequest request, List<StreamChunk> chunks, StreamEnd end, List<Duration> chunkDelays,
                  Set<RequestParameter> ignoredParameters, Map<String, Number> uncheckedOptions) implements RecordedInteraction {
        public Stream(String provider, ChatCompletionRequest request, List<StreamChunk> chunks, StreamEnd end, List<Duration> chunkDelays,
                      Set<RequestParameter> ignoredParameters) {
            this(provider, request, chunks, end, chunkDelays, ignoredParameters, Map.of());
        }

        public Stream(String provider, ChatCompletionRequest request, List<StreamChunk> chunks, StreamEnd end, List<Duration> chunkDelays) {
            this(provider, request, chunks, end, chunkDelays, Set.of());
        }

        public Stream {
            ignoredParameters = Set.copyOf(ignoredParameters);
            uncheckedOptions = Map.copyOf(uncheckedOptions);
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(end, "end");
            chunks = List.copyOf(chunks);
            chunkDelays = List.copyOf(chunkDelays);
            if (!chunkDelays.isEmpty() && chunkDelays.size() != chunks.size()) {
                throw new IllegalArgumentException(
                        "a stream with timings needs one delay per chunk: " + chunks.size() + " chunks, " + chunkDelays.size() + " delays");
            }
        }

        @Override
        public Operation operation() {
            return Operation.STREAM;
        }

        @Override
        public Duration latency() {
            return chunkDelays.stream().reduce(Duration.ZERO, Duration::plus);
        }
    }

    record Embedding(String provider, EmbeddingRequest request, EmbeddingOutcome outcome, Duration latency) implements RecordedInteraction {
        public Embedding {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(latency, "latency");
        }

        @Override
        public Operation operation() {
            return Operation.EMBEDDING;
        }
    }
}
