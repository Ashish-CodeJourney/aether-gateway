package com.aether.gateway.providers.anthropic.wire;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * {@code stopDetails} says more about a {@code refusal}: its
 * {@code category} names the policy. {@code guardrailAction} is Amazon
 * Bedrock's, when a guardrail looked at the call, and
 * {@code guardrailTrace} what it did, when it is configured to say so.
 * {@code error} stands in place of an answer.
 */
public record WireAnthropicResponse(
        String id,
        String type,
        String role,
        String model,
        List<WireAnthropicContentBlock> content,
        String stopReason,
        WireAnthropicUsage usage,
        JsonNode stopDetails,
        @JsonProperty("amazon-bedrock-guardrailAction") String guardrailAction,
        @JsonProperty("amazon-bedrock-trace") JsonNode guardrailTrace,
        JsonNode error) {

    public WireAnthropicResponse(String id, String type, String role, String model, List<WireAnthropicContentBlock> content,
                                 String stopReason, WireAnthropicUsage usage) {
        this(id, type, role, model, content, stopReason, usage, null, null, null, null);
    }
}
