package com.aether.gateway.providers.ollama.wire;

import tools.jackson.databind.JsonNode;

/**
 * Shape of both Ollama's non-streaming {@code /api/chat} response and
 * each line of its NDJSON streaming response - Ollama reuses this exact
 * envelope per streamed line, with {@code done=false} until the final
 * line, matching the real Ollama API (not modelled on OpenAI's
 * delta/chunk shape at all, deliberately: this is what makes it a real
 * second wire format for the contract suite to prove against, not a
 * relabelled copy of the OpenAI one).
 *
 * <p>{@code doneReason} is {@code stop} or, when the answer reached its token limit, {@code length}.
 * {@code error} is a failure that happened after the 200.
 */
public record WireOllamaChatResponse(
        String model, WireOllamaMessage message, boolean done, Integer promptEvalCount, Integer evalCount, JsonNode error,
        String doneReason) {

    public WireOllamaChatResponse(String model, WireOllamaMessage message, boolean done, Integer promptEvalCount, Integer evalCount) {
        this(model, message, done, promptEvalCount, evalCount, null, null);
    }
}
