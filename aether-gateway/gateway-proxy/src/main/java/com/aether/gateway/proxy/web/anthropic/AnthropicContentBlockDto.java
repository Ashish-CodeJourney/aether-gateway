package com.aether.gateway.proxy.web.anthropic;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record AnthropicContentBlockDto(String type, String text, String id, String name, JsonNode input) {

    public static AnthropicContentBlockDto text(String text) {
        return new AnthropicContentBlockDto("text", text, null, null, null);
    }

    public static AnthropicContentBlockDto toolUse(String id, String name, JsonNode input) {
        return new AnthropicContentBlockDto("tool_use", null, id, name, input);
    }
}
