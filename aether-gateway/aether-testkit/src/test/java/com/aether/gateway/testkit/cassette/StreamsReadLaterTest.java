package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.StreamResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aether.gateway.testkit.cassette.Recorded.liveStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A gateway's stream is a call for each time it is read, and so are the recordings of it. */
class StreamsReadLaterTest {

    private final CassetteStore store = CassetteStore.inMemory();
    private final AtomicInteger asked = new AtomicInteger();

    /** Tells every caller another address. */
    private final ProviderAdapter live = new ProviderAdapter() {
        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return Recorded.answer("Fine");
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return liveStream(Recorded.chunks("Mail ", asked.incrementAndGet() + "@example.com"), null);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }
    };

    private CassetteSession session(CassetteMode mode) {
        return CassetteSession.builder().store(store).name("later").mode(mode).answeringAsReplayed()
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
    }

    private static ChatCompletionRequest asking(ChatMessage... messages) {
        return new ChatCompletionRequest("m", List.of(messages), true);
    }

    private static Throwable failureOf(Flow.Publisher<StreamChunk> stream) {
        try {
            return StreamResult.of(stream).error().orElseThrow();
        } catch (AssertionError thrown) {
            return thrown;
        }
    }

    @Test
    void everyReadingIsRecordedAndReplayedAsOne() {
        try (CassetteSession session = session(CassetteMode.RECORD)) {
            Flow.Publisher<StreamChunk> stream = AetherTestGateway.of(session.provider(live)).stream(asking(ChatMessage.user("Where?")));
            assertThat(session.interactions()).isEmpty();

            assertThat(StreamResult.of(stream).text()).isEqualTo("Mail [EMAIL_1]");
            assertThat(StreamResult.of(stream).text()).isEqualTo("Mail [EMAIL_1]");
            assertThat(session.interactions()).hasSize(2);
        }
        assertThat(asked).hasValue(2);

        try (CassetteSession session = session(CassetteMode.REPLAY)) {
            Flow.Publisher<StreamChunk> stream = AetherTestGateway.of(session.provider(live)).stream(asking(ChatMessage.user("Where?")));
            StreamResult.of(stream);
            StreamResult.of(stream);
            session.verifyAllInteractionsUsed();
            assertThat(failureOf(stream)).isInstanceOf(CassetteMismatchError.class).hasMessageContaining("no unused recording left");
        }
        assertThat(asked).hasValue(2);
    }

    @Test
    void aRequestThatWasNotRecordedFailsWhenItsStreamIsRead() {
        session(CassetteMode.RECORD).close();
        CassetteSession session = session(CassetteMode.REPLAY);

        Flow.Publisher<StreamChunk> stream = AetherTestGateway.of(session.provider(live)).stream(asking(ChatMessage.user("Where?")));
        assertThat(session.mismatches()).isEmpty();

        assertThat(failureOf(stream)).isInstanceOf(CassetteMismatchError.class);
        assertThat(session.mismatches()).hasSize(1);
    }

    @Test
    void anAnswerNobodyCanPlaceIsRefusedWhenTheStreamIsRead() {
        CassetteSession session = session(CassetteMode.RECORD);
        Flow.Publisher<StreamChunk> stream = AetherTestGateway.of(session.provider(live))
                .stream(asking(ChatMessage.user("Where?"), ChatMessage.assistant("Mail [EMAIL_1]"), ChatMessage.user("Go on")));

        assertThat(failureOf(stream)).isInstanceOf(AssertionError.class).hasMessageContaining("message object");
        assertThat(asked).hasValue(0);
        assertThatThrownBy(session::close).isInstanceOf(AssertionError.class).hasMessageContaining("was not written");
    }
}
