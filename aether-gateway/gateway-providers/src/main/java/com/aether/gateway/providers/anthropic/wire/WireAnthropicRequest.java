package com.aether.gateway.providers.anthropic.wire;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * {@code maxTokens} serialises to the required {@code max_tokens} field.
 * {@code system}, {@code tools} and {@code toolChoice} are null when the
 * caller sent none; the adapter's mapper omits nulls rather than sending
 * e.g. {@code "system": null}, which the API rejects.
 */
public record WireAnthropicRequest(
        String anthropicVersion,
        String model,
        List<WireAnthropicMessage> messages,
        Integer maxTokens,
        Object system,
        Boolean stream,
        List<WireAnthropicTool> tools,
        JsonNode toolChoice,
        WireThinking thinking,
        Double temperature,
        List<String> stopSequences,
        Double topP,
        Integer topK) {

    /** The count_tokens endpoint rejects generation-only fields such as {@code max_tokens} and {@code stream}. */
    public WireAnthropicRequest forTokenCount() {
        return new WireAnthropicRequest(
                anthropicVersion, model, messages, null, system, null, tools, toolChoice, thinking, null, null, null, null);
    }

    public WireAnthropicRequest forHostedPlatform(String platformVersion, boolean sendStreamFlag) {
        return new WireAnthropicRequest(
                platformVersion, null, messages, maxTokens, system, sendStreamFlag ? stream : null, tools, toolChoice, thinking,
                temperature, stopSequences, topP, topK);
    }
}
