package com.aether.gateway.providers.anthropic.wire;

import com.aether.gateway.core.domain.Attachment;

/** An image or document block's {@code source}: inline {@code base64} data, or a {@code url}. */
public record WireAnthropicSource(String type, String mediaType, String data, String url) {

    public static WireAnthropicSource from(Attachment attachment) {
        return attachment.isInline()
                ? new WireAnthropicSource("base64", attachment.mediaType(), attachment.data(), null)
                : new WireAnthropicSource("url", null, null, attachment.url());
    }
}
