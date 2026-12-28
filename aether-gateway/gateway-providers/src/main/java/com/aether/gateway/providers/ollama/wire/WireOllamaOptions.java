package com.aether.gateway.providers.ollama.wire;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record WireOllamaOptions(
        Double temperature,
        @JsonProperty("num_predict") Integer numPredict,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> stop,
        @JsonProperty("top_p") Double topP,
        @JsonProperty("top_k") Integer topK,
        Long seed,
        @JsonProperty("frequency_penalty") Double frequencyPenalty,
        @JsonProperty("presence_penalty") Double presencePenalty) {

    public WireOllamaOptions(Double temperature, Integer numPredict, List<String> stop, Double topP, Integer topK, Long seed) {
        this(temperature, numPredict, stop, topP, topK, seed, null, null);
    }
}
