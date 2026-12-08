package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HeuristicTierClassifierTest {

    private final HeuristicTierClassifier classifier = new HeuristicTierClassifier(200, 4);

    private static ChatCompletionRequest request(List<ChatMessage> messages, List<String> tools) {
        return new ChatCompletionRequest("smart", messages, false, null, tools);
    }

    private static ChatCompletionRequest ask(String content) {
        return request(List.of(new ChatMessage("user", content)), List.of());
    }

    @Test
    void aShortPlainQuestionGoesToTheCheapTier() {
        assertThat(classifier.classify(ask("What is the capital of France?"))).isEqualTo(Tier.CHEAP);
    }

    @Test
    void aPromptLongerThanTheCharacterLimitGoesToTheStrongTier() {
        assertThat(classifier.classify(ask("a".repeat(201)))).isEqualTo(Tier.STRONG);
    }

    @Test
    void aPromptExactlyAtTheCharacterLimitStaysCheap() {
        assertThat(classifier.classify(ask("a".repeat(200)))).isEqualTo(Tier.CHEAP);
    }

    @Test
    void aPromptContainingACodeFenceGoesToTheStrongTier() {
        assertThat(classifier.classify(ask("fix this ```int x;```"))).isEqualTo(Tier.STRONG);
    }

    @Test
    void aRequestOfferingToolsGoesToTheStrongTier() {
        var withTools = request(List.of(new ChatMessage("user", "weather?")), List.of("{\"type\":\"function\"}"));

        assertThat(classifier.classify(withTools)).isEqualTo(Tier.STRONG);
    }

    @Test
    void aConversationDeeperThanTheMessageLimitGoesToTheStrongTier() {
        var deep = request(List.of(
                new ChatMessage("user", "hi"), new ChatMessage("assistant", "hello"),
                new ChatMessage("user", "and?"), new ChatMessage("assistant", "yes"),
                new ChatMessage("user", "ok")), List.of());

        assertThat(classifier.classify(deep)).isEqualTo(Tier.STRONG);
    }

    @Test
    void aConversationAtTheMessageLimitStaysCheap() {
        var atLimit = request(List.of(
                new ChatMessage("user", "hi"), new ChatMessage("assistant", "hello"),
                new ChatMessage("user", "and?"), new ChatMessage("assistant", "yes")), List.of());

        assertThat(classifier.classify(atLimit)).isEqualTo(Tier.CHEAP);
    }
}
