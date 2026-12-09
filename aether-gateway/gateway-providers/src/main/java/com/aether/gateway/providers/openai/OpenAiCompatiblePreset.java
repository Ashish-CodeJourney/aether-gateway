package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.providers.AttachmentSupport;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Issue #117: what one named OpenAI-compatible provider can honour, taken
 * from its public API documentation. Anything it cannot honour is refused
 * with a 400 before the upstream call instead of being sent and silently
 * ignored or rejected with a provider-specific error.
 */
public record OpenAiCompatiblePreset(
        AttachmentSupport attachments, boolean jsonSchema, boolean seed, Set<String> reasoningEfforts,
        boolean embeddings, boolean batches) {

    private static final Set<String> ANY_EFFORT = Set.of("low", "medium", "high");
    private static final AttachmentSupport NO_DOCUMENTS = new AttachmentSupport(false, true, false);

    public static final OpenAiCompatiblePreset GENERIC =
            new OpenAiCompatiblePreset(new AttachmentSupport(true, true, false), true, true, ANY_EFFORT, true, true);

    private static final Map<String, OpenAiCompatiblePreset> PRESETS = Map.of(
            "openrouter", new OpenAiCompatiblePreset(new AttachmentSupport(true, true, false), true, true, ANY_EFFORT, true, false),
            "mistral", new OpenAiCompatiblePreset(NO_DOCUMENTS, false, false, ANY_EFFORT, true, false),
            "deepseek", new OpenAiCompatiblePreset(NO_DOCUMENTS, false, false, ANY_EFFORT, false, false),
            "xai", new OpenAiCompatiblePreset(NO_DOCUMENTS, true, false, ANY_EFFORT, false, false),
            "together", new OpenAiCompatiblePreset(NO_DOCUMENTS, true, true, ANY_EFFORT, true, false),
            "groq", new OpenAiCompatiblePreset(NO_DOCUMENTS, true, true, ANY_EFFORT, false, true),
            "cohere", new OpenAiCompatiblePreset(new AttachmentSupport(false, false, false), false, true, Set.of("high"), true, false));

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

    Optional<String> refusal(ChatCompletionRequest request) {
        Optional<String> attachment = attachments.refusal(request);
        if (attachment.isPresent()) {
            return attachment;
        }
        if (!jsonSchema && request.responseFormat() instanceof ResponseFormat.JsonSchema) {
            return Optional.of("response_format json_schema (use json_object)");
        }
        if (!seed && request.options().seed() != null) {
            return Optional.of("seed");
        }
        if (request.thinking() != null && !reasoningEfforts.contains(request.thinking().effort())) {
            return Optional.of("reasoning_effort '" + request.thinking().effort() + "' (it accepts " + reasoningEfforts + ")");
        }
        return Optional.empty();
    }
}
