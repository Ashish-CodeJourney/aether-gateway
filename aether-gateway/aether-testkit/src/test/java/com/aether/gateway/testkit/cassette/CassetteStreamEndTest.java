package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.StreamCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** While recording, an answer has ended when its last chunk has come, whatever the connection does after that. */
class CassetteStreamEndTest {

    private final CassetteStore store = CassetteStore.inMemory();

    private CassetteSession recording(boolean asReplayed) {
        CassetteSession.Builder builder = CassetteSession.builder().store(store).name("end").mode(CassetteMode.RECORD)
                .redaction(Redaction.defaults().secrets("walrus-parade")).environment(RecordingEnvironment.of(property -> null, variable -> null));
        return (asReplayed ? builder.answeringAsReplayed() : builder).open();
    }

    /** Sends these chunks at once, and then does what a connection can do. */
    private static final class Provider implements Flow.Publisher<StreamChunk> {
        private final List<StreamChunk> chunks;
        private final Consumer<Flow.Subscriber<? super StreamChunk>> afterwards;
        private final AtomicBoolean asked = new AtomicBoolean();
        private final AtomicBoolean cancelled = new AtomicBoolean();

        private Provider(List<StreamChunk> chunks, Consumer<Flow.Subscriber<? super StreamChunk>> afterwards) {
            this.chunks = chunks;
            this.afterwards = afterwards;
        }

        @Override
        public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                    if (!asked.compareAndSet(false, true)) {
                        return;
                    }
                    chunks.forEach(subscriber::onNext);
                    afterwards.accept(subscriber);
                }

                @Override
                public void cancel() {
                    cancelled.set(true);
                }
            });
        }
    }

    private static final class Reader implements Flow.Subscriber<StreamChunk> {
        private final List<StreamChunk> chunks = new CopyOnWriteArrayList<>();
        private final CompletableFuture<String> end = new CompletableFuture<>();

        @Override
        public void onSubscribe(Flow.Subscription given) {
            given.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(StreamChunk chunk) {
            chunks.add(chunk);
        }

        @Override
        public void onError(Throwable failure) {
            end.complete(failure.toString());
        }

        @Override
        public void onComplete() {
            end.complete("completed");
        }

        String ended() {
            return end.completeOnTimeout("never", 200, TimeUnit.MILLISECONDS).join();
        }
    }

    private StreamEnd recordedEnd() {
        return ((RecordedInteraction.Stream) Cassette.parse(store.read("end").orElseThrow()).interactions().getFirst()).end();
    }

    private static Reader read(CassetteSession session, Provider provider) {
        Reader reader = new Reader();
        session.stream("p", Recorded.askStreaming("hi"), () -> provider).subscribe(reader);
        return reader;
    }

    @Test
    void anAnswerIsPassedOnAtItsLastChunkAlthoughTheConnectionStaysOpen() {
        Provider staysOpen = new Provider(Recorded.chunks("one ", "two"), subscriber -> { });
        try (CassetteSession session = recording(true)) {
            Reader reader = read(session, staysOpen);

            assertThat(reader.ended()).isEqualTo("completed");
            assertThat(reader.chunks).hasSize(3);
            assertThat(staysOpen.cancelled).isTrue();
        }
        assertThat(recordedEnd()).isEqualTo(new StreamEnd.Completed());
    }

    @Test
    void aConnectionThatIsResetAfterTheLastChunkIsNoFailure() {
        try (CassetteSession session = recording(true)) {
            Reader reader = read(session, new Provider(Recorded.chunks("one"), subscriber -> subscriber.onError(new IllegalStateException("reset"))));

            assertThat(reader.ended()).isEqualTo("completed");
            assertThat(reader.chunks).hasSize(2);
        }
        assertThat(recordedEnd()).isEqualTo(new StreamEnd.Completed());
    }

    @Test
    void oneThatIsResetBeforeItIsStillAFailure() {
        try (CassetteSession session = recording(true)) {
            List<StreamChunk> cutShort = Recorded.chunks("one", "two").subList(0, 2);
            Reader reader = read(session, new Provider(cutShort, subscriber -> subscriber.onError(new ProviderStreamException(502, "reset", "reset", true))));

            assertThat(reader.ended()).contains("reset");
        }
        assertThat(recordedEnd()).isInstanceOf(StreamEnd.ProviderFailure.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCollectorThatStopsAtTheLastChunkHasReadAWholeAnswer(boolean asReplayed) {
        try (CassetteSession session = recording(asReplayed)) {
            ProviderResponse answer = StreamCollector.ignoringText().collectAsync(
                    session.stream("p", Recorded.askStreaming("hi"), () -> new Provider(Recorded.chunks("one"), subscriber -> { })))
                    .completeOnTimeout(null, 1, TimeUnit.SECONDS).join();

            assertThat(answer).isInstanceOf(ProviderResponse.Completion.class);
        }
        assertThat(recordedEnd()).isEqualTo(new StreamEnd.Completed());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anAnswerThatCannotBeMaskedEndsInAFailureAndNotInSilence(boolean asReplayed) {
        CassetteSession session = recording(asReplayed);
        Provider provider = new Provider(Recorded.chunks("{\"walrus-parade\":1,", "\"WALRUS-PARADE\":2}"), Flow.Subscriber::onComplete);

        assertThat(read(session, provider).ended()).contains("CassetteSecretException");
        assertThatThrownBy(session::close).isInstanceOf(CassetteSecretException.class);
        assertThat(store.read("end")).isEmpty();
    }
}
