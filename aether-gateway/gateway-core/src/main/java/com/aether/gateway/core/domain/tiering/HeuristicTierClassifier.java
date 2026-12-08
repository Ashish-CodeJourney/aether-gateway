package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;

import java.util.Objects;

/**
 * Issue #28's default classifier: a request is "easy" (cheap tier) unless
 * it uses tools, contains a code fence, is longer than {@code maxPromptChars}
 * in total, or is a conversation deeper than {@code maxMessages}.
 */
public record HeuristicTierClassifier(int maxPromptChars, int maxMessages) implements TierClassifier {

    public static final int DEFAULT_MAX_PROMPT_CHARS = 2000;
    public static final int DEFAULT_MAX_MESSAGES = 6;
    private static final String CODE_FENCE = "```";

    public static HeuristicTierClassifier defaults() {
        return new HeuristicTierClassifier(DEFAULT_MAX_PROMPT_CHARS, DEFAULT_MAX_MESSAGES);
    }

    @Override
    public Tier classify(ChatCompletionRequest request) {
        if (request.usesTools() || request.messages().size() > maxMessages) {
            return Tier.STRONG;
        }
        var contents = request.messages().stream().map(ChatMessage::content).filter(Objects::nonNull).toList();
        int totalChars = contents.stream().mapToInt(String::length).sum();
        boolean hasCode = contents.stream().anyMatch(c -> c.contains(CODE_FENCE));
        return totalChars > maxPromptChars || hasCode ? Tier.STRONG : Tier.CHEAP;
    }
}
