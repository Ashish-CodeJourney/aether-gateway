package com.aether.gateway.proxy.web.anthropic;

import tools.jackson.databind.JsonNode;

public record AnthropicSseEvent(String event, JsonNode data) {
}
