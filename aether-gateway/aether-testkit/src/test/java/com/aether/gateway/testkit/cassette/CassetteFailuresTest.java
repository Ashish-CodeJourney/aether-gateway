package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.ChatResult;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.StreamResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static org.assertj.core.api.Assertions.assertThat;

/** The failures a mock can be told to give, recorded in the current cassette format and replayed. */
class CassetteFailuresTest {

    static Stream<Failure> failures() {
        return Stream.of(Failure.rateLimited(Duration.ofSeconds(3)));
    }

    private static CassetteSession session(CassetteStore store, CassetteMode mode) {
        return CassetteSession.builder().store(store).name("failures").mode(mode)
                .environment(RecordingEnvironment.of(name -> null, name -> null)).open();
    }

    /** All a caller and a test can see of a chat and a stream that failed. */
    private static List<Object> seenBy(ProviderAdapter provider) {
        AetherTestGateway gateway = AetherTestGateway.builder().provider(provider).maxRetriesPerProvider(0).build();
        ChatResult chat = gateway.chat(Recorded.ask("hi"));
        Stream<String> chatAttempts = errorTypes(gateway);
        StreamResult stream = StreamResult.of(gateway.stream(Recorded.askStreaming("hi")));
        ProviderStreamException broken = (ProviderStreamException) stream.error().orElseThrow();
        ProviderResponse.ProviderError refused = chat.error().orElseThrow();
        return List.of(refused.errorCode(), refused.httpStatus(), refused.message(), chatAttempts.toList(),
                broken.errorCode(), broken.httpStatus(), broken.getMessage(), stream.text(), errorTypes(gateway).toList());
    }

    private static Stream<String> errorTypes(AetherTestGateway gateway) {
        return gateway.lastCall().attempts().stream().map(attempt -> attempt.errorType().orElse("none"));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void aFailureIsRecordedAndReplaysAsTheSameError(Failure failure) {
        MockLlm live = MockLlm.named("primary");
        live.when(anyRequest()).thenFail(failure);
        CassetteStore store = CassetteStore.inMemory();
        List<Object> recorded;
        try (CassetteSession session = session(store, CassetteMode.RECORD)) {
            recorded = seenBy(session.provider(live));
        }

        String json = store.read("failures").orElseThrow();
        assertThat(json).contains("\"version\": 2");
        assertThat(Cassette.parse(json).toJson()).isEqualTo(json);
        CassetteSession replay = session(store, CassetteMode.REPLAY);
        assertThat(seenBy(replay.provider("primary"))).isEqualTo(recorded);
        replay.verifyAllInteractionsUsed();
    }
}
