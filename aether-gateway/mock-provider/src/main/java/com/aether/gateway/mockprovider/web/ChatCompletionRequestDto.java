package com.aether.gateway.mockprovider.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** {@code tools} is read only for each tool's {@code function.name}; the rest of the definition is irrelevant to a mock. {@code parameters} is every other field. */
public record ChatCompletionRequestDto(
        String model, List<ChatMessageDto> messages, Boolean stream, List<JsonNode> tools,
        @JsonProperty("stream_options") StreamOptionsDto streamOptions,
        @JsonAnySetter Map<String, JsonNode> parameters) {

    public List<String> toolNames() {
        return tools == null ? List.of() : tools.stream()
                .map(tool -> tool.path("function").path("name").asString())
                .toList();
    }

    /** Whether the conversation asks what the request's parameters were, which is how a test sees what a gateway sent. */
    public boolean asksForItsParameters() {
        String last = messages.getLast().content();
        return last != null && last.contains("list the parameters you received");
    }

    public String describeParameters() {
        if (parameters == null || parameters.isEmpty()) {
            return "no parameters";
        }
        return parameters.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(parameter -> parameter.getKey() + "=" + parameter.getValue())
                .collect(Collectors.joining(", "));
    }

    public boolean includeStreamUsage() {
        return streamOptions != null && Boolean.TRUE.equals(streamOptions.includeUsage());
    }
}
