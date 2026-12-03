package com.aether.gateway.providers.gemini.wire;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record WireGeminiGenerationConfig(WireGeminiThinkingConfig thinkingConfig) {
}
