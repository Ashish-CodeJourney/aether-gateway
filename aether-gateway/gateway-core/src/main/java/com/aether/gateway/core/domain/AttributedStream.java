package com.aether.gateway.core.domain;

import java.util.Optional;
import java.util.concurrent.Flow;

/**
 * A routed stream that can say which provider served it. Routing
 * settles before the stream's first signal (a chunk, completion, or a
 * failure before any chunk) is delivered, so the attribution is present
 * from that point on and empty before it. Its usage is filled in when the
 * chunk that carries it arrives, so read that part once the stream has
 * ended.
 */
public interface AttributedStream extends Flow.Publisher<ProviderResponse.StreamChunk> {
    Optional<StreamAttribution> attribution();

    /** What {@code stream} says about its route so far; empty for a stream that did not come from a router. */
    static Optional<StreamAttribution> attributionOf(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        return stream instanceof AttributedStream attributed ? attributed.attribution() : Optional.empty();
    }
}
