package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.StreamResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Penalties, biases and what a provider ignored, in the cassette format that added them (version 2). */
class CassetteParametersTest {

    private static final GenerationOptions EVERY_NEW_PARAMETER = GenerationOptions.NONE
            .withFrequencyPenalty(0.5).withPresencePenalty(-0.25).withLogitBias(Map.of("50256", -100, "42", 5)).withParallelToolCalls(false);

    private static ChatCompletionRequest ask(GenerationOptions options) {
        return Recorded.ask("hi").withOptions(options);
    }

    private static CassetteSession session(CassetteStore store, CassetteMode mode) {
        return CassetteSession.builder().store(store).name("parameters").mode(mode)
                .environment(RecordingEnvironment.of(name -> null, name -> null)).open();
    }

    private static CassetteStore recorded(GenerationOptions options) {
        CassetteStore store = CassetteStore.inMemory();
        try (CassetteSession session = session(store, CassetteMode.RECORD)) {
            MockLlm live = MockLlm.named("primary").ignores(RequestParameter.FREQUENCY_PENALTY, RequestParameter.LOGIT_BIAS).alwaysReplies("ok");
            AetherTestGateway gateway = AetherTestGateway.of(session.provider(live));
            gateway.chat(ask(options));
            StreamResult.of(gateway.stream(Recorded.askStreaming("hi").withOptions(options)));
        }
        return store;
    }

    @Test
    void everyNewParameterIsRecordedAndReadBack() {
        String json = recorded(EVERY_NEW_PARAMETER).read("parameters").orElseThrow();

        assertThat(json).contains("\"frequencyPenalty\": 0.5").contains("\"presencePenalty\": -0.25")
                .contains("\"logitBias\": { \"42\": 5, \"50256\": -100 }").contains("\"parallelToolCalls\": false")
                .contains("\"ignoredParameters\": [\"frequency_penalty\", \"logit_bias\"]");
        assertThat(((RecordedInteraction.Chat) Cassette.parse(json).interactions().getFirst()).request().options()).isEqualTo(EVERY_NEW_PARAMETER);
        assertThat(Cassette.parse(json).toJson()).isEqualTo(json);
    }

    static Stream<GenerationOptions> otherValues() {
        return Stream.of(EVERY_NEW_PARAMETER.withFrequencyPenalty(1.0), EVERY_NEW_PARAMETER.withPresencePenalty(null),
                EVERY_NEW_PARAMETER.withLogitBias(Map.of("42", 6)), EVERY_NEW_PARAMETER.withParallelToolCalls(true));
    }

    @ParameterizedTest
    @MethodSource("otherValues")
    void aRequestWithAnotherValueIsNotAnsweredFromTheCassette(GenerationOptions other) {
        CassetteSession replay = session(recorded(EVERY_NEW_PARAMETER), CassetteMode.REPLAY);

        assertThatThrownBy(() -> AetherTestGateway.of(replay.provider("primary")).chat(ask(other))).isInstanceOf(CassetteMismatchError.class);
    }

    @Test
    void aFieldCanBeLeftOutOfTheComparison() {
        assertThat(MatchRules.REQUEST_FIELDS).contains("frequencyPenalty", "presencePenalty", "logitBias", "parallelToolCalls");
    }

    @Test
    void replayReportsWhatTheRecordedProviderIgnored() {
        CassetteSession replay = session(recorded(EVERY_NEW_PARAMETER), CassetteMode.REPLAY);
        AetherTestGateway gateway = AetherTestGateway.of(replay.provider("primary"));

        assertThat(gateway.chat(ask(EVERY_NEW_PARAMETER)).ignoredParameters())
                .containsExactlyInAnyOrder(RequestParameter.FREQUENCY_PENALTY, RequestParameter.LOGIT_BIAS);
        assertThat(StreamResult.of(gateway.stream(Recorded.askStreaming("hi").withOptions(EVERY_NEW_PARAMETER))).ignoredParameters())
                .containsExactlyInAnyOrder(RequestParameter.FREQUENCY_PENALTY, RequestParameter.LOGIT_BIAS);
        replay.verifyAllInteractionsUsed();
    }

    @Test
    void strictIsARoutingChoiceAndNotPartOfARecording() {
        GenerationOptions supported = GenerationOptions.NONE.withPresencePenalty(1.0);
        CassetteStore store = recorded(supported.withStrict(true));

        assertThat(store.read("parameters").orElseThrow()).doesNotContain("strict");
        assertThat(AetherTestGateway.of(session(store, CassetteMode.REPLAY).provider("primary")).chat(ask(supported)).text()).isEqualTo("ok");
    }

    @Test
    void aVersion1CassetteCannotHoldThem() {
        assertThatThrownBy(() -> Cassette.parse("""
                {"version": 1, "format": "aether-cassette", "interactions": [{"provider": "p", "operation": "chat",
                 "request": {"model": "m", "messages": [{"role": "user", "content": "hi"}], "frequencyPenalty": 0.5},
                 "error": {"code": "provider_error", "message": "down", "status": 503, "retryable": true}}]}"""))
                .isInstanceOf(CassetteFormatException.class)
                .hasMessageContaining("Unknown field \"frequencyPenalty\"").hasMessageContaining("version 1 has no such field");
    }

    @Test
    void anUnknownIgnoredParameterIsRefusedByName() {
        assertThatThrownBy(() -> Cassette.parse("""
                {"version": 2, "format": "aether-cassette", "interactions": [{"provider": "p", "operation": "chat",
                 "request": {"model": "m", "messages": [{"role": "user", "content": "hi"}]}, "ignoredParameters": ["mood"],
                 "error": {"code": "provider_error", "message": "down", "status": 503, "retryable": true}}]}"""))
                .isInstanceOf(CassetteFormatException.class).hasMessageContaining("ignoredParameters").hasMessageContaining("mood");
    }
}
