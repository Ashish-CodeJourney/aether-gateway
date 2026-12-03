package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TokenEstimatorTest {

    private final TokenEstimator estimator = new TokenEstimator(500);

    @Test
    void estimatesPromptTokensFromMessageContentLength() {
        var request = new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "a".repeat(40))), false);

        long estimate = estimator.estimatePessimisticTotal(request);

        // 40 chars / 4 ~= 10 prompt tokens, plus the configured 500-token
        // pessimistic output assumption.
        assertThat(estimate).isEqualTo(510);
    }

    @Test
    void sumsAcrossMultipleMessages() {
        var request = new ChatCompletionRequest("mock", List.of(
                new ChatMessage("system", "a".repeat(20)),
                new ChatMessage("user", "b".repeat(20))), false);

        long estimate = estimator.estimatePessimisticTotal(request);

        assertThat(estimate).isEqualTo(10 + 500);
    }

    @Test
    void everyMessageContributesAtLeastOneToken() {
        var request = new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "hi")), false);

        long estimate = estimator.estimatePessimisticTotal(request);

        assertThat(estimate).isEqualTo(1 + 500);
    }

    private static ChatCompletionRequest request(ThinkingConfig thinking, GenerationOptions options) {
        return new ChatCompletionRequest("mock", List.of(new ChatMessage("user", "a".repeat(40))), false, null, List.of(), null, thinking, options);
    }

    @Test
    void usesTheClientsMaxTokensInsteadOfTheAssumedOutputWhenItIsSet() {
        long estimate = estimator.estimatePessimisticTotal(request(null, new GenerationOptions(64, List.of(), null, null, null)));

        assertThat(estimate).isEqualTo(10 + 64);
    }

    @Test
    void addsTheReasoningBudgetBecauseThinkingTokensAreOutputToo() {
        long estimate = estimator.estimatePessimisticTotal(request(new ThinkingConfig(2048), GenerationOptions.NONE));

        assertThat(estimate).isEqualTo(10 + 500 + 2048);
    }
}
