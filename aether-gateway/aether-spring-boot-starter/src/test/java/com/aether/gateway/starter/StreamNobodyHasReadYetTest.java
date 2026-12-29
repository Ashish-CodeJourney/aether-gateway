package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamCollector;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Chunks are read ahead of the reader, but not ahead of there being one:
 * whatever type of provider is asked, nothing is sent and no limit runs
 * until the stream is read.
 */
class StreamNobodyHasReadYetTest {

    private static final Duration FIRST_CHUNK = Duration.ofSeconds(3);

    @TempDir
    Path dir;

    private static final class Counting extends Dispatcher {
        private final WireStandIns standIns = new WireStandIns();
        private final AtomicInteger requests = new AtomicInteger();

        @Override
        public MockResponse dispatch(RecordedRequest request) {
            requests.incrementAndGet();
            return standIns.dispatch(request);
        }
    }

    @Test
    void asksNoProviderForAnythingAndHasAllItsTimeLeftOnceItIsRead() throws IOException {
        Counting server = new Counting();
        EveryProviderType.withStarter(dir, server, new String[] {"aether.routing.timeouts.first-chunk=" + FIRST_CHUNK.toMillis() + "ms"},
                (chat, streams, costs) -> {
                    Map<String, Flow.Publisher<StreamChunk>> unread = new TreeMap<>();
                    EveryProviderType.names().forEach(provider -> unread.put(provider, streams.stream(
                            ChatCompletionRequest.builder(EveryProviderType.routeTo(provider)).user("Hello?").streamed().build())));

                    Thread.sleep(FIRST_CHUNK.plusMillis(200));

                    assertThat(server.requests).hasValue(0);
                    unread.forEach((provider, stream) -> {
                        ProviderResponse answer = StreamCollector.ignoringText().collect(stream);
                        assertThat(answer).as(provider).isInstanceOfSatisfying(Completion.class,
                                completion -> assertThat(completion.upstreamAttempts()).as(provider).isEqualTo(1));
                    });
                });
    }
}
