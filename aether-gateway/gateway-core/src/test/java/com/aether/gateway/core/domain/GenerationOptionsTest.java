package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GenerationOptionsTest {

    private static ChatCompletionRequest request(GenerationOptions options) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, null, options);
    }

    @Test
    void aRequestWithoutOptionsHasNone() {
        assertThat(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false).options()).isEqualTo(GenerationOptions.NONE);
    }

    @Test
    void routingToAnUpstreamModelKeepsTheOptions() {
        var options = new GenerationOptions(256, List.of("END"), 0.9, 40, 7L);

        assertThat(request(options).withModel("upstream").options()).isEqualTo(options);
    }

    @Test
    void rejectsNonPositiveMaxTokensAndOutOfRangeTopP() {
        assertThatThrownBy(() -> new GenerationOptions(0, List.of(), null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationOptions(null, List.of(), 1.5, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationOptions(null, List.of(), null, 0, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsPenaltiesAndBiasesAtTheirLimitsAndRejectsThemBeyond() {
        assertThat(GenerationOptions.NONE.withFrequencyPenalty(-2.0).withPresencePenalty(2.0).withLogitBias(Map.of("1", -100, "2", 100)))
                .satisfies(o -> assertThat(o.logitBias()).containsEntry("1", -100).containsEntry("2", 100));
        assertThatThrownBy(() -> GenerationOptions.NONE.withFrequencyPenalty(2.1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("frequency_penalty must be between -2 and 2");
        assertThatThrownBy(() -> GenerationOptions.NONE.withPresencePenalty(-2.1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("presence_penalty must be between -2 and 2");
        assertThatThrownBy(() -> GenerationOptions.NONE.withFrequencyPenalty(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GenerationOptions.NONE.withLogitBias(Map.of("1", 101)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("logit_bias");
        assertThatThrownBy(() -> GenerationOptions.NONE.withLogitBias(Map.of("1", -101))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNullStopListBecomesEmpty() {
        assertThat(new GenerationOptions(null, null, null, null, null).stop()).isEmpty();
    }

    @Test
    void requestsThatDifferOnlyInMaxTokensHaveDifferentCacheKeys() {
        assertThat(CacheKey.exactHash(request(new GenerationOptions(100, List.of(), null, null, null))))
                .isNotEqualTo(CacheKey.exactHash(request(new GenerationOptions(200, List.of(), null, null, null))));
    }

    @Test
    void requestsThatDifferOnlyInStopSequencesHaveDifferentCacheKeys() {
        assertThat(CacheKey.exactHash(request(new GenerationOptions(null, List.of("A"), null, null, null))))
                .isNotEqualTo(CacheKey.exactHash(request(new GenerationOptions(null, List.of("B"), null, null, null))));
    }

    @Test
    void emptyOptionsLeaveTheCacheKeyUnchanged() {
        assertThat(CacheKey.exactHash(request(GenerationOptions.NONE)))
                .isEqualTo(CacheKey.exactHash(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, null)));
    }
}
