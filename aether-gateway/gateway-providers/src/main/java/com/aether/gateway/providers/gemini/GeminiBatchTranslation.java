package com.aether.gateway.providers.gemini;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.providers.gemini.wire.WireGeminiResponse;
import tools.jackson.databind.JsonNode;

/**
 * The parts of a Gemini batch shared by the Gemini API's batch
 * mode and Vertex AI batch prediction: a domain request becomes a
 * {@code GenerateContentRequest}, and a {@code GenerateContentResponse}
 * or error becomes a {@link BatchOutcome}.
 */
public final class GeminiBatchTranslation {

    private GeminiBatchTranslation() {
    }

    public static JsonNode request(ChatCompletionRequest request) {
        return request(request, GeminiParameters.GEMINI_API);
    }

    public static JsonNode request(ChatCompletionRequest request, ParameterSupport parameters) {
        try {
            return GeminiMessages.mapper().valueToTree(GeminiMessages.toWireRequest(request, parameters));
        } catch (ProviderStreamException e) {
            throw new BatchProviderException(400, e.getMessage());
        }
    }

    public static BatchOutcome outcome(String providerName, String model, String customId, JsonNode response) {
        JsonNode withIndexes = response.deepCopy();
        withIndexes.path("candidates").forEach(candidate -> {
            if (candidate instanceof tools.jackson.databind.node.ObjectNode object && !object.has("index")) {
                object.put("index", 0);
            }
        });
        WireGeminiResponse wire = GeminiMessages.mapper().treeToValue(withIndexes, WireGeminiResponse.class);
        return BatchOutcome.succeeded(customId, GeminiMessages.toDomainResponse(providerName, model, wire));
    }

    public static BatchOutcome error(String customId, JsonNode error) {
        int code = error.path("code").asInt(500);
        return BatchOutcome.failed(customId, code >= 100 && code < 600 ? code : 500, "provider_error",
                error.path("message").asString("The provider failed this request"));
    }

    /** Maps a Gemini or Vertex batch state to OpenAI's batch status names. */
    public static String status(String state) {
        return switch (state.replaceFirst("^(BATCH|JOB)_STATE_", "")) {
            case "RUNNING" -> "in_progress";
            case "SUCCEEDED", "PARTIALLY_SUCCEEDED" -> "completed";
            case "FAILED" -> "failed";
            case "CANCELLING" -> "cancelling";
            case "CANCELLED" -> "cancelled";
            case "EXPIRED" -> "expired";
            default -> "validating";
        };
    }

}
