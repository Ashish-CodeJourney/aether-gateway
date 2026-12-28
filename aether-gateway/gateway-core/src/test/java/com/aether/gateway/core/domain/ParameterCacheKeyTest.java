package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ParameterCacheKeyTest {

    private static final GenerationOptions NONE = GenerationOptions.NONE;

    private static ChatCompletionRequest request(GenerationOptions options) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hello")), false, null, null, null, null, options);
    }

    static Stream<Arguments> answersThatMayDiffer() {
        return Stream.of(
                Arguments.of("frequency_penalty", NONE.withFrequencyPenalty(0.5), NONE.withFrequencyPenalty(0.6)),
                Arguments.of("presence_penalty", NONE.withPresencePenalty(0.5), NONE.withPresencePenalty(0.6)),
                Arguments.of("logit_bias token", NONE.withLogitBias(Map.of("1", 5)), NONE.withLogitBias(Map.of("2", 5))),
                Arguments.of("logit_bias value", NONE.withLogitBias(Map.of("1", 5)), NONE.withLogitBias(Map.of("1", 6))),
                Arguments.of("which penalty", NONE.withFrequencyPenalty(0.5), NONE.withPresencePenalty(0.5)),
                Arguments.of("strict", NONE.withSeed(1L), NONE.withSeed(1L).withStrict(true)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("answersThatMayDiffer")
    void separatesTheExactKeyAndTheSemanticFingerprint(String name, GenerationOptions one, GenerationOptions other) {
        assertThat(CacheKey.exactHash(request(one))).isNotEqualTo(CacheKey.exactHash(request(other)));
        assertThat(CacheKey.exactHash(request(one))).isNotEqualTo(CacheKey.exactHash(request(NONE)));
        assertThat(CacheKey.parametersToken(request(one))).isNotEqualTo(CacheKey.parametersToken(request(other)));
    }

    @Test
    void theOrderLogitBiasIsWrittenInDoesNotMatter() {
        Map<String, Integer> forward = new LinkedHashMap<>();
        forward.put("1", 1);
        forward.put("2", 2);
        Map<String, Integer> backward = new LinkedHashMap<>();
        backward.put("2", 2);
        backward.put("1", 1);

        assertThat(CacheKey.exactHash(request(NONE.withLogitBias(forward)))).isEqualTo(CacheKey.exactHash(request(NONE.withLogitBias(backward))));
        assertThat(CacheKey.parametersToken(request(NONE.withLogitBias(forward))))
                .isEqualTo(CacheKey.parametersToken(request(NONE.withLogitBias(backward))));
    }

    @Test
    void theSemanticTokenCanSitInACommaSeparatedFingerprint() {
        assertThat(CacheKey.parametersToken(request(NONE.withLogitBias(Map.of("1", 1, "2", 2))))).get().asString()
                .startsWith("params:").doesNotContain(",");
    }

    private static final ChatCompletionRequest WITH_TOOLS = new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hello")), false,
            0.7, List.of("{\"type\":\"function\"}"), "auto", null, new GenerationOptions(100, List.of("END"), 0.9, 40, 7L));

    @Test
    void aRequestForOneToolCallAtATimeHasAnEntryOfItsOwn() {
        ChatCompletionRequest oneAtATime = WITH_TOOLS.withOptions(WITH_TOOLS.options().withParallelToolCalls(false));

        assertThat(CacheKey.exactHash(oneAtATime)).isNotEqualTo(CacheKey.exactHash(WITH_TOOLS));
        assertThat(CacheKey.parametersToken(oneAtATime)).isNotEqualTo(CacheKey.parametersToken(WITH_TOOLS));
    }

    static Stream<UnaryOperator<GenerationOptions>> explicitDefaults() {
        return Stream.of(
                options -> options.withFrequencyPenalty(0.0), options -> options.withFrequencyPenalty(-0.0),
                options -> options.withPresencePenalty(0.0), options -> options.withPresencePenalty(-0.0),
                options -> options.withLogitBias(Map.of("1", 0, "2", 0)), options -> options.withParallelToolCalls(true),
                options -> options.withFrequencyPenalty(-0.0).withPresencePenalty(0.0).withLogitBias(Map.of("1", 0)).withParallelToolCalls(true));
    }

    @ParameterizedTest
    @MethodSource("explicitDefaults")
    void writingDownTheApisDefaultIsTheSameRequestAsLeavingItOut(UnaryOperator<GenerationOptions> withDefault) {
        ChatCompletionRequest explicit = WITH_TOOLS.withOptions(withDefault.apply(WITH_TOOLS.options()));
        ChatCompletionRequest strict = WITH_TOOLS.withOptions(WITH_TOOLS.options().withStrict(true));
        ChatCompletionRequest strictAndExplicit = WITH_TOOLS.withOptions(withDefault.apply(strict.options()));

        assertThat(CacheKey.exactHash(explicit)).isEqualTo("64e3a60d174f9af56a33d850d382744a9e16f8f3191a558b013da9df50775b30");
        assertThat(CacheKey.parametersToken(explicit)).isEmpty();
        assertThat(CacheKey.exactHash(strictAndExplicit)).isEqualTo(CacheKey.exactHash(strict));
        assertThat(CacheKey.parametersToken(strictAndExplicit)).isEqualTo(CacheKey.parametersToken(strict));
    }

    @Test
    void aZeroBiasNextToAnotherOneDoesNotSeparateEntries() {
        assertThat(CacheKey.exactHash(request(NONE.withLogitBias(Map.of("1", 5, "2", 0)))))
                .isEqualTo(CacheKey.exactHash(request(NONE.withLogitBias(Map.of("1", 5)))));
    }

    @Test
    void theToolCallSettingOfARequestWithoutToolsDoesNotSeparateEntries() {
        assertThat(CacheKey.exactHash(request(NONE.withParallelToolCalls(false)))).isEqualTo(CacheKey.exactHash(request(NONE)));
        assertThat(CacheKey.parametersToken(request(NONE.withParallelToolCalls(false)))).isEmpty();
    }

    /** Hashes computed by the release before these parameters existed. */
    @Test
    void theKeyOfARequestWithoutTheseParametersIsWhatItAlwaysWas() {
        ChatCompletionRequest plain = new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hello")), false, null, null);
        ChatCompletionRequest olderDefaults = request(new GenerationOptions(null, List.of(), 1.0, null, null)).withTemperature(1.0);
        ChatCompletionRequest thinking = WITH_TOOLS.withTemperature(null).withThinking(new ThinkingConfig(2048));

        assertThat(CacheKey.exactHash(plain)).isEqualTo("6eafbc14bfe1a77a6b40c26af306212d4b02e7855bfdca2d461f9ef7f5670e2c");
        assertThat(CacheKey.exactHash(WITH_TOOLS)).isEqualTo("64e3a60d174f9af56a33d850d382744a9e16f8f3191a558b013da9df50775b30");
        assertThat(CacheKey.exactHash(olderDefaults)).isEqualTo("b4b6993dec8e8eaeb23d8f594f7827f648730094419256b2866cfeff4f8abe88");
        assertThat(CacheKey.exactHash(thinking)).isEqualTo("fa1a37ac9ca80b506067f86ec46d704f7f72ebd98dce889ea6d4c17738d34b2f");
        assertThat(List.of(plain, WITH_TOOLS, olderDefaults, thinking)).allSatisfy(request ->
                assertThat(CacheKey.parametersToken(request)).isEmpty());
    }

    /** A caller that wants its parameters applied as asked must not get an answer generated with others. */
    @Test
    void aStrictRequestSharesASemanticEntryOnlyWithOneThatAsksForTheSame() {
        ChatCompletionRequest warm = request(NONE.withStrict(true)).withTemperature(0.1);
        List<ChatCompletionRequest> others = List.of(
                warm.withTemperature(0.2), warm.withOptions(NONE), warm.withOptions(warm.options().withSeed(7L)),
                warm.withOptions(warm.options().withTopK(3)), warm.withOptions(warm.options().withTopP(0.5)),
                request(NONE.withStrict(true).withSeed(7L).withTopK(3)),
                warm.withOptions(new GenerationOptions(10, List.of(), null, null, null).withStrict(true)),
                warm.withOptions(new GenerationOptions(null, List.of("END"), null, null, null).withStrict(true)));

        assertThat(others).extracting(CacheKey::parametersToken).doesNotContain(CacheKey.parametersToken(warm)).doesNotHaveDuplicates();
        assertThat(CacheKey.parametersToken(request(NONE.withStrict(true)).withTemperature(0.1))).isEqualTo(CacheKey.parametersToken(warm));
    }

    @Test
    void strictModeWithNothingToBeStrictAboutSharesThePlainEntry() {
        assertThat(CacheKey.exactHash(request(NONE.withStrict(true)))).isEqualTo(CacheKey.exactHash(request(NONE)));
        assertThat(CacheKey.parametersToken(request(NONE.withStrict(true)))).isEmpty();
    }
}
