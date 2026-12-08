package com.aether.gateway.providers.anthropic.wire;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ThinkingBlock;
import tools.jackson.databind.JsonNode;

/**
 * One outbound content block: {@code text}, {@code tool_use} (an earlier
 * assistant tool call being replayed), {@code tool_result}, or a replayed
 * {@code thinking}/{@code redacted_thinking} block, or an {@code image}/
 * {@code document} block with its {@code source}. Fields not used by a
 * block's type stay null and are omitted by the adapter's mapper.
 */
public record WireAnthropicRequestBlock(
        String type,
        String text,
        String id,
        String name,
        JsonNode input,
        String toolUseId,
        String content,
        String thinking,
        String signature,
        String data,
        WireAnthropicSource source,
        WireCacheControl cacheControl) {

    public static WireAnthropicRequestBlock text(String text) {
        return new WireAnthropicRequestBlock("text", text, null, null, null, null, null, null, null, null, null, null);
    }

    public static WireAnthropicRequestBlock toolUse(String id, String name, JsonNode input) {
        return new WireAnthropicRequestBlock("tool_use", null, id, name, input, null, null, null, null, null, null, null);
    }

    public static WireAnthropicRequestBlock toolResult(String toolUseId, String content) {
        return new WireAnthropicRequestBlock("tool_result", null, null, null, null, toolUseId, content, null, null, null, null, null);
    }

    public static WireAnthropicRequestBlock thinking(ThinkingBlock block) {
        return new WireAnthropicRequestBlock(
                block.type(), null, null, null, null, null, null, block.thinking(), block.signature(), block.data(), null, null);
    }

    public static WireAnthropicRequestBlock attachment(Attachment attachment) {
        String type = attachment.kind() == Attachment.Kind.IMAGE ? "image" : "document";
        return new WireAnthropicRequestBlock(
                type, null, null, null, null, null, null, null, null, null, WireAnthropicSource.from(attachment), null);
    }

    public WireAnthropicRequestBlock withCacheControl(WireCacheControl marker) {
        return new WireAnthropicRequestBlock(type, text, id, name, input, toolUseId, content, thinking, signature, data, source, marker);
    }
}
