package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import com.aether.gateway.testkit.VirtualClock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The record-and-replay part of docs/guides/testkit.md: its snippets run
 * here, and the cassette and the messages it shows are compared with the
 * real ones, so the guide cannot drift from what the TestKit does.
 */
class CassetteGuideExamplesTest {

    private static final Path GUIDE = Path.of("..", "..", "docs", "guides", "testkit.md");
    private static final Path CASSETTES = Path.of("src/test/resources/aether-cassettes");
    private static final String GUIDE_CASSETTE = "OrderAssistantReplayTest/cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown";
    private static final RecordingEnvironment DEVELOPER_MACHINE = RecordingEnvironment.of(key -> null, key -> null);

    private static String guide() throws IOException {
        return Files.readString(GUIDE);
    }

    @Test
    void theCassetteShownInTheGuideIsTheOneATestReplays() throws IOException {
        assertThat(guide()).contains("```json\n" + Files.readString(CASSETTES.resolve(GUIDE_CASSETTE + ".json")) + "```");
    }

    @Test
    void withoutJUnit() {
        try (CassetteSession session = CassetteSession.builder()
                .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
                .name("OrderAssistantReplayTest/cancelsAnOrderOnTheFallbackWhenThePrimaryIsDown")
                .mode(RecordingEnvironment.system().mode(CassetteMode.REPLAY))
                .matching(MatchRules.defaults().ignoring("temperature", "maxTokens"))
                .redaction(Redaction.defaults().secrets(System.getenv("OPENAI_API_KEY")).excludeFields("response.id"))
                .open()) {
            AetherTestGateway gateway = AetherTestGateway.builder()
                    .providers(session.provider("primary"), session.provider("fallback"))
                    .route("gpt-4o", "primary", "fallback")
                    .build();

            assertThat(gateway.chat("gpt-4o", "Cancel order 42").text()).isEqualTo("Order 42 is cancelled.");

            assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
            session.verifyAllInteractionsUsed();
        }
    }

    @Test
    void theMismatchMessageShownInTheGuide() throws IOException {
        CassetteSession session = CassetteSession.builder().store(CassetteStore.directory(CASSETTES)).name(GUIDE_CASSETTE).open();
        AetherTestGateway gateway = AetherTestGateway.of(session.provider("primary"), session.provider("fallback"));

        assertThatThrownBy(() -> gateway.chat("gpt-4o-mini", "Cancel order 43"))
                .isInstanceOf(CassetteMismatchError.class)
                .satisfies(mismatch -> assertThat(guide()).contains("```text\n" + mismatch.getMessage() + "\n```"));
    }

    @Test
    void theRefusalToWriteASecretShownInTheGuide() throws IOException {
        String key = "sk-proj-Zx9Qw7Er5Ty3Ui1Op0As8Df6Gh4Jk2Lz";
        CassetteSession session = CassetteSession.builder()
                .store(CassetteStore.inMemory())
                .name("OrderAssistantTest/callsTheApi")
                .mode(CassetteMode.RECORD)
                .environment(DEVELOPER_MACHINE)
                .open();
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Call the API")), false, null,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"call\",\"parameters\":{\"" + key + "\":{\"type\":\"string\"}}}}"));
        session.chat("primary", request, () -> Recorded.answer("Done"));

        assertThatThrownBy(session::close)
                .isInstanceOf(CassetteSecretException.class)
                .satisfies(refusal -> assertThat(guide()).contains("```text\n" + refusal.getMessage() + "\n```"));
    }

    @Test
    void recordingAroundAnyCallNotOnlyAProviderAdapter() {
        CassetteStore store = CassetteStore.inMemory();
        ChatCompletionRequest request = new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "Cancel order 42")), false);

        try (CassetteSession session = CassetteSession.builder()
                .store(store).name("orders/cancel").mode(CassetteMode.RECORD).environment(DEVELOPER_MACHINE).open()) {
            ProviderResponse answer = session.chat("my-client", request, () -> Recorded.answer("Order 42 is cancelled."));

            assertThat(answer).isEqualTo(Recorded.answer("Order 42 is cancelled."));
        }
        try (CassetteSession session = CassetteSession.builder().store(store).name("orders/cancel").open()) {
            ProviderResponse answer = session.chat("my-client", request, () -> {
                throw new AssertionError("replay must not call the model");
            });

            assertThat(answer).isEqualTo(Recorded.answer("Order 42 is cancelled."));
        }
    }

    @Test
    void recordedTimingsAreSpentOnTheVirtualClock() {
        CassetteStore store = CassetteStore.inMemory();
        AtomicLong twoSecondsPerReading = new AtomicLong();
        try (CassetteSession recording = CassetteSession.builder()
                .store(store).name("orders/slow-stream").mode(CassetteMode.RECORD).environment(DEVELOPER_MACHINE)
                .recordTimings(() -> twoSecondsPerReading.addAndGet(Duration.ofSeconds(2).toNanos()))
                .open()) {
            MockLlm live = MockLlm.named("primary").alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord()));
            AetherTestGateway.of(recording.provider(live)).stream("gpt-4o", "count");
        }

        VirtualClock clock = new VirtualClock();
        CassetteSession session = CassetteSession.builder()
                .store(store)
                .name("orders/slow-stream")
                .replayTimings(clock)
                .open();
        AetherTestGateway gateway = AetherTestGateway.builder().clock(clock).providers(session.provider("primary")).build();

        assertThat(gateway.stream("gpt-4o", "count").text()).isEqualTo("one two three");
        assertThat(gateway.lastCall().duration()).isGreaterThanOrEqualTo(Duration.ofSeconds(4));

        AetherTestGateway instant = AetherTestGateway.of(CassetteSession.builder().store(store).name("orders/slow-stream").open().provider("primary"));
        instant.stream("gpt-4o", "count");
        assertThat(instant.lastCall().duration()).isEqualTo(Duration.ZERO);
    }
}
