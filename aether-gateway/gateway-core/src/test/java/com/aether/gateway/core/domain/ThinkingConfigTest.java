package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ThinkingConfigTest {

    @Test
    void mapsEachReasoningEffortToAThinkingBudget() {
        assertThat(ThinkingConfig.fromReasoningEffort("low")).contains(new ThinkingConfig(2048));
        assertThat(ThinkingConfig.fromReasoningEffort("medium")).contains(new ThinkingConfig(8192));
        assertThat(ThinkingConfig.fromReasoningEffort("high")).contains(new ThinkingConfig(16384));
    }

    @Test
    void noReasoningEffortMeansNoThinking() {
        assertThat(ThinkingConfig.fromReasoningEffort(null)).isEmpty();
        assertThat(ThinkingConfig.fromReasoningEffort("none")).isEmpty();
    }

    @Test
    void rejectsAnUnknownReasoningEffort() {
        assertThatThrownBy(() -> ThinkingConfig.fromReasoningEffort("extreme"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reasoning_effort");
    }

    @Test
    void acceptsTheMinimumBudgetAndRejectsAnythingBelowIt() {
        assertThat(new ThinkingConfig(ThinkingConfig.MIN_BUDGET_TOKENS).budgetTokens()).isEqualTo(1024);
        assertThatThrownBy(() -> new ThinkingConfig(1023))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("budget_tokens");
    }

    @Test
    void aRequestKeepsItsThinkingConfigWhenRoutedToAnUpstreamModel() {
        var request = new ChatCompletionRequest("alias", List.of(new ChatMessage("user", "hi")), false, null, null, null, new ThinkingConfig(4096));

        assertThat(request.withModel("claude-sonnet-4-5").thinking()).isEqualTo(new ThinkingConfig(4096));
    }

    @Test
    void exceedsReportsWhetherABudgetIsOverAKeysCap() {
        assertThat(new ThinkingConfig(4096).exceeds(4096)).isFalse();
        assertThat(new ThinkingConfig(4097).exceeds(4096)).isTrue();
        assertThat(Optional.of(new ThinkingConfig(4097)).filter(t -> t.exceeds(4096))).isPresent();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"low,low", "medium,medium", "high,high"})
    void anEffortGivenByTheClientMapsBackToTheSameEffort(String requested, String expected) {
        assertThat(ThinkingConfig.fromReasoningEffort(requested).orElseThrow().effort()).isEqualTo(expected);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1024,low", "2048,low", "2049,medium", "8192,medium", "8193,high", "32000,high"})
    void anExplicitBudgetMapsToTheNearestEffortAtOrAboveIt(int budget, String expected) {
        assertThat(new ThinkingConfig(budget).effort()).isEqualTo(expected);
    }
}
