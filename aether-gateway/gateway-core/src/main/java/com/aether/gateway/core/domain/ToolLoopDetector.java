package com.aether.gateway.core.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

public final class ToolLoopDetector {

    private ToolLoopDetector() {
    }

    public static Optional<ToolCallFingerprint> detect(
            List<ChatMessage> messages, UnaryOperator<String> canonicalizeArguments, int threshold) {
        if (threshold <= 0) {
            return Optional.empty();
        }
        Map<ToolCallFingerprint, Long> counts = messages.stream()
                .flatMap(message -> message.toolCalls().stream())
                .map(call -> ToolCallFingerprint.of(call.functionName(), canonicalizeArguments.apply(call.argumentsJson())))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        return counts.entrySet().stream()
                .filter(entry -> entry.getValue() >= threshold)
                .map(Map.Entry::getKey)
                .findFirst();
    }
}
