package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StreamFailuresTest {

    private static final List<StreamChunk> RECEIVED_AT_ONCE = List.of(
            new StreamChunk("c1", 0, "On ", false), new StreamChunk("c1", 1, "its way", false), new StreamChunk("c1", 2, "", true));

    /** Asks for one chunk each time it is told to. */
    private static final class SlowReader extends BaseSubscriber<StreamChunk> {
        private final List<StreamChunk> read = new ArrayList<>();
        private final List<Throwable> failures = new ArrayList<>();

        @Override
        protected void hookOnSubscribe(Subscription subscription) {
        }

        @Override
        protected void hookOnNext(StreamChunk chunk) {
            read.add(chunk);
        }

        @Override
        protected void hookOnError(Throwable failure) {
            failures.add(failure);
        }
    }

    /** Decoders split what has arrived into several items, and pass a failure on before the items nobody has asked for yet. */
    @Test
    void whatArrivedBeforeAFailureIsReadBeforeItHoweverSlowlyItIsRead() {
        Flux<StreamChunk> lostAfterwards = Flux.just(RECEIVED_AT_ONCE)
                .concatWith(Flux.error(new IOException("connection reset")))
                .flatMapIterable(chunks -> chunks);
        SlowReader reader = new SlowReader();
        JdkFlowAdapter.flowPublisherToFlux(StreamFailures.publish(lostAfterwards)).subscribe(reader);

        for (int chunk = 0; chunk < RECEIVED_AT_ONCE.size(); chunk++) {
            assertThat(reader.failures).isEmpty();
            reader.request(1);
        }

        assertThat(reader.read).isEqualTo(RECEIVED_AT_ONCE);
        assertThat(reader.failures).singleElement().isInstanceOf(ProviderStreamException.class);
    }
}
