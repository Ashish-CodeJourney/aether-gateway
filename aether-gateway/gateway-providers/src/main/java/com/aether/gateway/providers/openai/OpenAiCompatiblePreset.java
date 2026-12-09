package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.providers.AttachmentSupport;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Issue #117: what one named OpenAI-compatible provider can honour, taken
 * from its public API documentation. Only what those docs explicitly rule
 * out is refused with a 400 before the upstream call; anything they are
 * silent on is sent and left to the provider.
 */
public record OpenAiCompatiblePreset(
        AttachmentSupport attachments, boolean jsonSchema, Set<String> reasoningEfforts, boolean embeddings, boolean batches) {

    private static final Set<String> ANY_EFFORT = Set.of("low", "medium", "high");
    private static final AttachmentSupport NO_DOCUMENT_URLS = new AttachmentSupport(true, true, false);

    public static final OpenAiCompatiblePreset GENERIC = new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, true);

    private static final Map<String, OpenAiCompatiblePreset> PRESETS = Map.of(
            "openrouter", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, false),
            "mistral", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, false),
            "deepseek", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, false, ANY_EFFORT, false, false),
            "xai", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, false, false),
            "together", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, false),
            "groq", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, false, true),
            "cohere", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, Set.of("high"), true, false));

    public static OpenAiCompatiblePreset forType(String type) {
        OpenAiCompatiblePreset preset = PRESETS.get(type);
        if (preset == null) {
            throw new IllegalArgumentException("Unknown OpenAI-compatible preset '" + type + "'; expected one of " + PRESETS.keySet());
        }
        return preset;
    }

    public static boolean isPreset(String type) {
        return PRESETS.containsKey(type);
    }

    public Optional<String> refusal(ChatCompletionRequest request) {
        Optional<String> attachment = attachments.refusal(request);
        if (attachment.isPresent()) {
            return attachment;
        }
        if (!jsonSchema && request.responseFormat() instanceof ResponseFormat.JsonSchema) {
            return Optional.of("response_format json_schema (use json_object)");
        }
        if (request.thinking() != null && !reasoningEfforts.contains(request.thinking().effort())) {
            return Optional.of("reasoning_effort '" + request.thinking().effort() + "' (it accepts " + reasoningEfforts + ")");
        }
        return Optional.empty();
    }
}
