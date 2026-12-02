package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticMatchingRuleTest {

    private static final CacheMatching SEMANTIC = new CacheMatching.Semantic(0.94);

    private static ChatCompletionRequest request(ThinkingConfig thinking) {
        return new ChatCompletionRequest("model", List.of(new ChatMessage("user", "hello")), false, null, List.of(), null, thinking);
    }

    @Test
    void keepsSemanticMatchingForARequestWithoutThinking() {
        assertThat(SemanticMatchingRule.effective(SEMANTIC, request(null))).isEqualTo(SEMANTIC);
    }

    @Test
    void fallsBackToExactMatchingWhenThinkingIsEnabled() {
        assertThat(SemanticMatchingRule.effective(SEMANTIC, request(new ThinkingConfig(2048))))
                .isInstanceOf(CacheMatching.ExactOnly.class);
    }

    @Test
    void leavesExactOnlyRoutesAlone() {
        CacheMatching exactOnly = new CacheMatching.ExactOnly();

        assertThat(SemanticMatchingRule.effective(exactOnly, request(new ThinkingConfig(2048)))).isEqualTo(exactOnly);
    }
}
