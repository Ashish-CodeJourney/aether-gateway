package com.aether.gateway.core.domain.injection;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class ToolResultScreener {

    private ToolResultScreener() {
    }

    public static ToolResultScreening screen(ChatCompletionRequest request, InjectionMode mode, PromptInjectionDetectorPort detector) {
        if (mode == InjectionMode.OFF) {
            return new ToolResultScreening.Passed(Map.of());
        }
        Map<String, Long> detections = request.messages().stream()
                .filter(message -> "tool".equals(message.role()))
                .map(message -> message.content())
                .filter(Objects::nonNull)
                .flatMap(text -> detector.detect(text).stream())
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        if (detections.isEmpty()) {
            return new ToolResultScreening.Passed(Map.of());
        }
        return mode == InjectionMode.BLOCK
                ? new ToolResultScreening.Blocked(detections)
                : new ToolResultScreening.Flagged(detections);
    }
}
