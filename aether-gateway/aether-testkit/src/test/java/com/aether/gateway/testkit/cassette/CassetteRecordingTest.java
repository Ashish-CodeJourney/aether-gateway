package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.testkit.StreamResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Recording: an explicit mode that calls the live source, keeps what came back and writes it when the session closes. */
class CassetteRecordingTest {

    private static final String NAME = "refunds";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);

    private static <T> Supplier<T> neverLive() {
        return () -> {
            throw new AssertionError("replay must never call the provider");
        };
    }

    private static CassetteSession.Builder session(CassetteStore store, CassetteMode mode) {
        return CassetteSession.builder().store(store).name(NAME).mode(mode).environment(DEVELOPER_MACHINE);
    }

    private static Flow.Publisher<StreamChunk> liveStream(RecordedInteraction.Stream script) {
        return new ReplayedStream(script, Optional.empty());
    }

    private static Cassette written(CassetteStore store) {
        return Cassette.parse(store.read(NAME).orElseThrow());
    }

    @Test
    void recordingCallsTheLiveSourceAndWritesTheCassetteWhenTheSessionCloses() {
        CassetteStore store = CassetteStore.inMemory();
        AtomicInteger liveCalls = new AtomicInteger();
        CassetteSession session = session(store, CassetteMode.RECORD).open();

        ProviderResponse answer = session.chat("primary", Recorded.ask("Can I get a refund?"), () -> {
            liveCalls.incrementAndGet();
            return Recorded.answer("Refund approved");
        });

        assertThat(session.recording()).isTrue();
        assertThat(answer).isEqualTo(Recorded.answer("Refund approved"));
        assertThat(liveCalls).hasValue(1);
        assertThat(session.interactions()).containsExactly(Recorded.chat("Can I get a refund?", "Refund approved"));
        assertThat(store.read(NAME)).isEmpty();

        session.close();
        session.close();

        assertThat(written(store).interactions()).containsExactly(Recorded.chat("Can I get a refund?", "Refund approved"));
    }

    @Test
    void whatWasRecordedIsWhatReplayAnswersWith() {
        CassetteStore store = CassetteStore.inMemory();
        EmbeddingRequest embedding = new EmbeddingRequest("text-embedding-3-small", List.of("refund policy"), null);
        EmbeddingOutcome vectors = new EmbeddingOutcome.Success(
                new EmbeddingResponse("text-embedding-3-small", List.of(new Embedding(0, List.of(0.25f, -0.5f))), 2));
        RecordedInteraction.Stream counting = Recorded.stream("Count", "one ", "two");
        try (CassetteSession recording = session(store, CassetteMode.RECORD).open()) {
            recording.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));
            StreamResult.of(recording.stream("primary", Recorded.askStreaming("Count"), () -> liveStream(counting)));
            recording.embed("primary", embedding, () -> vectors);
        }

        CassetteSession replay = session(store, CassetteMode.REPLAY).open();

        assertThat(replay.chat("primary", Recorded.ask("Can I get a refund?"), neverLive())).isEqualTo(Recorded.answer("Refund approved"));
        assertThat(StreamResult.of(replay.stream("primary", Recorded.askStreaming("Count"), neverLive())).chunks()).isEqualTo(counting.chunks());
        assertThat(replay.embed("primary", embedding, neverLive())).isEqualTo(vectors);
        replay.verifyAllInteractionsUsed();
    }

    @Test
    void recordingAgainReplacesTheWholeCassette() {
        CassetteStore store = CassetteStore.inMemory();
        store.write(NAME, Cassette.of(List.of(Recorded.chat("Old question", "Old answer"))).toJson());

        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            session.chat("primary", Recorded.ask("New question"), () -> Recorded.answer("New answer"));
        }

        assertThat(written(store).interactions()).containsExactly(Recorded.chat("New question", "New answer"));
    }

    @Test
    void recordMissingReplaysACassetteThatExistsAndRecordsOneThatDoesNot() {
        CassetteStore store = CassetteStore.inMemory();

        try (CassetteSession first = session(store, CassetteMode.RECORD_MISSING).open()) {
            assertThat(first.recording()).isTrue();
            first.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));
        }
        try (CassetteSession second = session(store, CassetteMode.RECORD_MISSING).open()) {
            assertThat(second.recording()).isFalse();
            assertThat(second.chat("primary", Recorded.ask("Can I get a refund?"), neverLive())).isEqualTo(Recorded.answer("Refund approved"));
        }
    }

    @Test
    void aDiscardedRecordingIsNotWritten() {
        CassetteStore store = CassetteStore.inMemory();
        CassetteSession session = session(store, CassetteMode.RECORD).open();
        session.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));

        session.discard();
        session.close();

        assertThat(store.read(NAME)).isEmpty();
    }

    @Test
    void aStreamIsRecordedWithHowItEnded() {
        CassetteStore store = CassetteStore.inMemory();
        List<StreamChunk> twoWords = List.of(new StreamChunk("c1", 0, "one ", false), new StreamChunk("c1", 1, "two ", false));
        RecordedInteraction.Stream lost = new RecordedInteraction.Stream("primary", Recorded.askStreaming("lost"), twoWords,
                new StreamEnd.ProviderFailure(200, "provider_error", "connection lost", false), List.of());
        RecordedInteraction.Stream garbled = new RecordedInteraction.Stream("primary", Recorded.askStreaming("garbled"), twoWords,
                new StreamEnd.OtherFailure("com.aether.gateway.testkit.cassette.ReplayedStreamException", "Unexpected character"), List.of());
        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            StreamResult.of(session.stream("primary", lost.request(), () -> liveStream(lost)));
            StreamResult.of(session.stream("primary", garbled.request(), () -> liveStream(garbled)));
            session.stream("primary", Recorded.askStreaming("cancelled"), () -> liveStream(Recorded.stream("cancelled", "one ", "two ", "three")))
                    .subscribe(new Flow.Subscriber<>() {
                        private Flow.Subscription subscription;

                        @Override
                        public void onSubscribe(Flow.Subscription given) {
                            subscription = given;
                            given.request(1);
                        }

                        @Override
                        public void onNext(StreamChunk chunk) {
                            subscription.cancel();
                        }

                        @Override
                        public void onError(Throwable failure) {
                        }

                        @Override
                        public void onComplete() {
                        }
                    });
        }

        assertThat(written(store).interactions()).containsExactly(lost, garbled,
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("cancelled"),
                        List.of(new StreamChunk("chatcmpl-2", 0, "one ", false)), new StreamEnd.Cancelled(), List.of()));
    }

    /** A live stream that answers its cancellation with a failure before the cancel has returned, as an HTTP client can. */
    private static Flow.Publisher<StreamChunk> failingWhenCancelled() {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long count) {
            }

            @Override
            public void cancel() {
                subscriber.onError(new ProviderStreamException(502, "provider_invalid_response", "the call was cancelled", true));
            }
        });
    }

    @Test
    void aStreamTheReaderCancelledIsRecordedAsCancelledWhateverTheLiveStreamAnswersItWith() {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            session.stream("primary", Recorded.askStreaming("cancelled"), CassetteRecordingTest::failingWhenCancelled)
                    .subscribe(new CancellingAtOnce());
        }

        assertThat(written(store).interactions()).containsExactly(
                new RecordedInteraction.Stream("primary", Recorded.askStreaming("cancelled"), List.of(), new StreamEnd.Cancelled(), List.of()));
    }

    private static final class CancellingAtOnce implements Flow.Subscriber<StreamChunk> {
        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.cancel();
        }

        @Override
        public void onNext(StreamChunk chunk) {
        }

        @Override
        public void onError(Throwable failure) {
        }

        @Override
        public void onComplete() {
        }
    }

    @Test
    void interactionsAreStoredInTheOrderTheyBegan() {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            Flow.Publisher<StreamChunk> slow = session.stream("primary", Recorded.askStreaming("Count"),
                    () -> liveStream(Recorded.stream("Count", "one ", "two")));
            session.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));
            StreamResult.of(slow);
        }

        assertThat(written(store).interactions())
                .containsExactly(Recorded.stream("Count", "one ", "two"), Recorded.chat("Can I get a refund?", "Refund approved"));
    }

    @Test
    void aProviderWithoutALiveAdapterCannotRecord() {
        CassetteSession session = session(CassetteStore.inMemory(), CassetteMode.RECORD).open();

        assertThatThrownBy(() -> session.provider("primary"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cassette \"refunds\" is being recorded, and provider \"primary\" has no live adapter to record from. "
                        + "Create it with provider(ProviderAdapter) instead.");
    }

    @Test
    void whatTheGatewayDoesNotSendToAProviderIsNotStored() {
        CassetteStore store = CassetteStore.inMemory();
        ChatCompletionRequest attributed = Recorded.ask("Can I get a refund?")
                .withAttribution(new RequestAttribution("customer-8841", "checkout", "key-internal-17"))
                .withToolResultFlags(List.of("ignore-previous-instructions"));

        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            session.chat("primary", attributed, () -> Recorded.answer("Refund approved"));
        }

        assertThat(store.read(NAME).orElseThrow())
                .doesNotContain("customer-8841").doesNotContain("checkout").doesNotContain("key-internal-17").doesNotContain("ignore-previous");
        assertThat(session(store, CassetteMode.REPLAY).open().chat("primary", attributed, neverLive())).isEqualTo(Recorded.answer("Refund approved"));
    }

    @Test
    void timingsAreRecordedOnlyWhenAskedFor() {
        CassetteStore store = CassetteStore.inMemory();
        AtomicLong nanos = new AtomicLong();
        try (CassetteSession session = session(store, CassetteMode.RECORD)
                .recordTimings(() -> nanos.addAndGet(Duration.ofMillis(250).toNanos())).open()) {
            session.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));
            StreamResult.of(session.stream("primary", Recorded.askStreaming("Count"), () -> liveStream(Recorded.stream("Count", "one ", "two"))));
        }

        List<RecordedInteraction> timed = written(store).interactions();

        assertThat(timed.get(0).latency()).isEqualTo(Duration.ofMillis(250));
        assertThat(((RecordedInteraction.Stream) timed.get(1)).chunkDelays())
                .containsExactly(Duration.ofMillis(250), Duration.ofMillis(250), Duration.ofMillis(250));

        try (CassetteSession untimed = session(store, CassetteMode.RECORD).open()) {
            untimed.chat("primary", Recorded.ask("Can I get a refund?"), () -> Recorded.answer("Refund approved"));
        }
        assertThat(store.read(NAME).orElseThrow()).doesNotContain("latencyMs");
    }

    @Test
    void theModeComesFromASystemPropertyThenAnEnvironmentVariableThenTheFallback() {
        assertThat(RecordingEnvironment.of(key -> null, key -> null).mode(CassetteMode.REPLAY)).isEqualTo(CassetteMode.REPLAY);
        assertThat(RecordingEnvironment.of(key -> null, key -> null).mode(CassetteMode.RECORD_MISSING)).isEqualTo(CassetteMode.RECORD_MISSING);
        assertThat(RecordingEnvironment.of(Map.of("aether.testkit.mode", "record")::get, key -> null).mode(CassetteMode.REPLAY))
                .isEqualTo(CassetteMode.RECORD);
        assertThat(RecordingEnvironment.of(key -> null, Map.of("AETHER_TESTKIT_MODE", "Record-Missing")::get).mode(CassetteMode.REPLAY))
                .isEqualTo(CassetteMode.RECORD_MISSING);
        assertThat(RecordingEnvironment.of(Map.of("aether.testkit.mode", "replay")::get, Map.of("AETHER_TESTKIT_MODE", "record")::get)
                .mode(CassetteMode.RECORD)).isEqualTo(CassetteMode.REPLAY);
        assertThatThrownBy(() -> RecordingEnvironment.of(Map.of("aether.testkit.mode", "rec")::get, key -> null).mode(CassetteMode.REPLAY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown cassette mode \"rec\" in aether.testkit.mode. Use replay, record or record-missing.");
        assertThatThrownBy(() -> RecordingEnvironment.of(key -> null, Map.of("AETHER_TESTKIT_MODE", "yes")::get).mode(CassetteMode.REPLAY))
                .hasMessage("Unknown cassette mode \"yes\" in AETHER_TESTKIT_MODE. Use replay, record or record-missing.");
    }

    @Test
    void theCassetteDirectoryCanComeFromTheEnvironment() {
        assertThat(RecordingEnvironment.of(key -> null, key -> null).cassetteDirectory()).isEmpty();
        assertThat(RecordingEnvironment.of(Map.of("aether.testkit.cassettes.dir", "build/cassettes")::get, key -> null).cassetteDirectory())
                .contains(Path.of("build/cassettes"));
        assertThat(RecordingEnvironment.of(key -> null, Map.of("AETHER_TESTKIT_CASSETTES_DIR", "/var/cassettes")::get).cassetteDirectory())
                .contains(Path.of("/var/cassettes"));
    }

    @Test
    void recordingIsRefusedOnCiUnlessItIsForced() {
        CassetteStore store = CassetteStore.inMemory();
        RecordingEnvironment ci = RecordingEnvironment.of(key -> null, Map.of("CI", "true")::get);
        RecordingEnvironment forcedByProperty = RecordingEnvironment.of(Map.of("aether.testkit.record-in-ci", "true")::get, Map.of("CI", "true")::get);
        RecordingEnvironment forcedByVariable = RecordingEnvironment.of(key -> null, Map.of("CI", "1", "AETHER_TESTKIT_RECORD_IN_CI", "true")::get);
        RecordingEnvironment notCi = RecordingEnvironment.of(key -> null, Map.of("CI", "false")::get);

        assertThatThrownBy(() -> CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD).environment(ci).open())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("""
                        Refusing to record cassette "refunds": the CI environment variable is set, and a CI run must only replay.
                        Record on a developer machine and commit the cassette. \
                        To record here on purpose, set -Daether.testkit.record-in-ci=true or AETHER_TESTKIT_RECORD_IN_CI=true.""");
        assertThatThrownBy(() -> CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD_MISSING).environment(ci).open())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Refusing to record cassette \"refunds\"");
        assertThat(CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD).environment(forcedByProperty).open().recording()).isTrue();
        assertThat(CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD).environment(forcedByVariable).open().recording()).isTrue();
        assertThat(CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD).environment(notCi).open().recording()).isTrue();

        store.write(NAME, Cassette.of(List.of(Recorded.chat("Can I get a refund?", "Refund approved"))).toJson());
        assertThat(CassetteSession.builder().store(store).name(NAME).mode(CassetteMode.RECORD_MISSING).environment(ci).open().recording()).isFalse();
        assertThat(CassetteSession.builder().store(store).name(NAME).environment(ci).open().recording()).isFalse();
    }

    @Test
    void aSessionNeedsAStoreAndAName() {
        assertThatThrownBy(() -> CassetteSession.builder().name(NAME).open())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A cassette session needs a store and a name: builder().store(...).name(...)");
        assertThatThrownBy(() -> CassetteSession.builder().name("../outside")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRequestThatArrivesAfterTheSessionClosedIsRefused() {
        CassetteSession session = session(CassetteStore.inMemory(), CassetteMode.RECORD).open();
        session.close();

        assertThatThrownBy(() -> session.chat("primary", Recorded.ask("late"), () -> Recorded.answer("too late")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The session for cassette \"refunds\" is closed; a request arrived after its test ended.");
    }

    @Test
    void aLiveCallThatThrowsIsNotRecorded() {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = session(store, CassetteMode.RECORD).open()) {
            assertThatThrownBy(() -> session.chat("primary", Recorded.ask("boom"), () -> {
                throw new IllegalStateException("adapter bug");
            })).isInstanceOf(IllegalStateException.class).hasMessage("adapter bug");
            session.chat("primary", new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "ok")), false), () -> Recorded.answer("fine"));
        }

        assertThat(written(store).interactions()).containsExactly(Recorded.chat("ok", "fine"));
    }
}
