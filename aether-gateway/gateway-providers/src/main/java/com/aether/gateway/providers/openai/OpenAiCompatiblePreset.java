package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.providers.AttachmentSupport;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.openai.wire.WireChatCompletionRequest;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What one named OpenAI-compatible provider can honour, taken
 * from its public API documentation. Only what those docs explicitly rule
 * out is refused with a 400 before the upstream call; anything they are
 * silent on is sent and left to the provider. An optional request
 * parameter is never a reason to refuse: {@code parameters} says which
 * ones are left out and reported instead.
 */
public record OpenAiCompatiblePreset(
        AttachmentSupport attachments, boolean jsonSchema, Set<String> reasoningEfforts, boolean embeddings, boolean batches,
        ParameterSupport parameters, boolean seedIsRandomSeed) {

    private static final Set<String> ANY_EFFORT = Set.of("low", "medium", "high");
    private static final AttachmentSupport NO_DOCUMENT_URLS = new AttachmentSupport(true, true, false);

    public static final OpenAiCompatiblePreset GENERIC = new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, true);

    /** OpenAI itself, whose models do not all take the same parameters. */
    public static final OpenAiCompatiblePreset OPENAI =
            new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, true, OpenAiParameters.OPENAI, false);

    private static final Map<String, OpenAiCompatiblePreset> PRESETS = Map.of(
            "openrouter", preset(true, ANY_EFFORT, true, false, OpenAiParameters.OPENROUTER),
            "mistral", new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, true, ANY_EFFORT, true, false, OpenAiParameters.MISTRAL, true),
            "deepseek", preset(false, ANY_EFFORT, false, false, OpenAiParameters.DEEPSEEK),
            "xai", preset(true, ANY_EFFORT, false, false, OpenAiParameters.XAI),
            "together", preset(true, ANY_EFFORT, true, false, OpenAiParameters.TOGETHER),
            "groq", preset(true, ANY_EFFORT, false, true, OpenAiParameters.GROQ),
            "cohere", preset(true, Set.of("high"), true, false, OpenAiParameters.COHERE));

    /** A provider that takes every parameter of OpenAI's API, whatever the model. */
    public OpenAiCompatiblePreset(
            AttachmentSupport attachments, boolean jsonSchema, Set<String> reasoningEfforts, boolean embeddings, boolean batches) {
        this(attachments, jsonSchema, reasoningEfforts, embeddings, batches, OpenAiParameters.ANY_SERVER, false);
    }

    private static OpenAiCompatiblePreset preset(
            boolean jsonSchema, Set<String> reasoningEfforts, boolean embeddings, boolean batches, ParameterSupport parameters) {
        return new OpenAiCompatiblePreset(NO_DOCUMENT_URLS, jsonSchema, reasoningEfforts, embeddings, batches, parameters, false);
    }

    WireChatCompletionRequest toWireRequest(ChatCompletionRequest request, boolean stream) {
        WireChatCompletionRequest wire = OpenAiWireMapping.toWireRequest(request, stream, parameters);
        return seedIsRandomSeed ? wire.withSeedAsRandomSeed() : wire;
    }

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
