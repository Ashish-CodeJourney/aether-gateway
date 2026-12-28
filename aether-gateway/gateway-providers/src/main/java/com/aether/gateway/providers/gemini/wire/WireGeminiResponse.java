package com.aether.gateway.providers.gemini.wire;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * A prompt that Gemini blocks has a {@code promptFeedback} with the
 * reason and no {@code candidates}. {@code error} is a failure that
 * happened after the 200.
 */
public record WireGeminiResponse(
        List<WireGeminiCandidate> candidates, WireGeminiUsageMetadata usageMetadata, WireGeminiPromptFeedback promptFeedback, JsonNode error) {

    public WireGeminiResponse(List<WireGeminiCandidate> candidates, WireGeminiUsageMetadata usageMetadata) {
        this(candidates, usageMetadata, null, null);
    }
}
