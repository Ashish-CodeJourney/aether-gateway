package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * One exchange with one provider adapter: the request exactly as the
 * adapter received it and what it answered, in the gateway's own domain
 * types rather than any provider's wire format. {@code simulated} is true
 * when the adapter was a {@link MockLlm} or another {@link SimulatedProvider}
 * such as a cassette in replay, false for any other adapter.
 * {@code latency} is measured on the gateway's virtual clock.
 */
public sealed interface ProviderInteraction
        permits ProviderInteraction.Chat, ProviderInteraction.Stream, ProviderInteraction.Embedding {

    /** Unique within the gateway, starting at 1 and increasing in the order exchanges began. */
    int id();

    String provider();

    Duration latency();

    boolean simulated();

    record Chat(int id, String provider, ChatCompletionRequest request, ProviderResponse response, Duration latency, boolean simulated)
            implements ProviderInteraction {
    }

    /** {@code error} is what ended the stream when it did not complete; {@code cancelled} is true when the subscriber stopped it before its last chunk. */
    record Stream(int id, String provider, ChatCompletionRequest request, List<StreamChunk> chunks, Optional<Throwable> error,
                  boolean cancelled, Duration latency, boolean simulated) implements ProviderInteraction {
        public Stream {
            chunks = List.copyOf(chunks);
        }
    }

    record Embedding(int id, String provider, EmbeddingRequest request, EmbeddingOutcome outcome, Duration latency, boolean simulated)
            implements ProviderInteraction {
    }
}
