package com.aether.gateway.providers.gemini.wire;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record WireGeminiGenerationConfig(
        Double temperature,
        Integer maxOutputTokens,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> stopSequences,
        Double topP,
        Integer topK,
        Long seed,
        Double frequencyPenalty,
        Double presencePenalty,
        WireGeminiThinkingConfig thinkingConfig,
        String responseMimeType,
        tools.jackson.databind.JsonNode responseSchema) {

    public WireGeminiGenerationConfig(
            Double temperature, Integer maxOutputTokens, List<String> stopSequences, Double topP, Integer topK, Long seed,
            WireGeminiThinkingConfig thinkingConfig, String responseMimeType, tools.jackson.databind.JsonNode responseSchema) {
        this(temperature, maxOutputTokens, stopSequences, topP, topK, seed, null, null, thinkingConfig, responseMimeType, responseSchema);
    }
}
