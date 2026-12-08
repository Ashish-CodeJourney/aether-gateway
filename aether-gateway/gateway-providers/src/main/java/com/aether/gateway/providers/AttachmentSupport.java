package com.aether.gateway.providers;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ContentNotSupported;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * What one provider accepts among image and document attachments, checked
 * before any upstream call so a refused attachment becomes a clear 400
 * ({@link ContentNotSupported}) rather than being silently dropped.
 */
public record AttachmentSupport(boolean documents, boolean imageUrls, boolean documentUrls) {

    public static final AttachmentSupport ALL = new AttachmentSupport(true, true, true);
    public static final AttachmentSupport INLINE_ONLY = new AttachmentSupport(true, false, false);

    /** A description of the first refused kind of content, or empty when everything is accepted. */
    public Optional<String> refusal(ChatCompletionRequest request) {
        if (!documents && contains(request, attachment -> attachment.kind() == Attachment.Kind.DOCUMENT)) {
            return Optional.of("document attachments");
        }
        if (!imageUrls && contains(request, attachment -> attachment.kind() == Attachment.Kind.IMAGE && !attachment.isInline())) {
            return Optional.of("images given by URL (send them inline as base64 data)");
        }
        if (!documentUrls && contains(request, attachment -> attachment.kind() == Attachment.Kind.DOCUMENT && !attachment.isInline())) {
            return Optional.of("documents given by URL (send them inline as base64 data)");
        }
        return Optional.empty();
    }

    public Optional<ProviderResponse.ProviderError> refusalError(String providerName, ChatCompletionRequest request) {
        return refusal(request).map(content -> ContentNotSupported.asProviderError(providerName, content));
    }

    public Optional<ProviderStreamException> refusalStreamError(String providerName, ChatCompletionRequest request) {
        return refusal(request).map(content -> ContentNotSupported.asStreamError(providerName, content));
    }

    private static boolean contains(ChatCompletionRequest request, Predicate<Attachment> match) {
        return request.messages().stream().flatMap(message -> message.attachments().stream()).anyMatch(match);
    }
}
