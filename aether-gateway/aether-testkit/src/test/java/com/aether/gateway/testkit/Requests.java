package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;

import java.util.List;

final class Requests {

    private Requests() {
    }

    static ChatCompletionRequest user(String model, String message) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", message)), false);
    }

    static ChatCompletionRequest user(String message) {
        return user("gpt-4o", message);
    }

    static ChatCompletionRequest withTools(String message, String... toolDefinitions) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", message)), false, null, List.of(toolDefinitions));
    }

    static String toolDefinition(String functionName) {
        return "{\"type\":\"function\",\"function\":{\"name\":\"" + functionName + "\",\"parameters\":{\"type\":\"object\"}}}";
    }
}
