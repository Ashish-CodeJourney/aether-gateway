package com.aether.gateway.core.domain;

/**
 * The most decoded attachment bytes one request may carry, checked before
 * quota, cache or any provider call. Attachments given by URL count as
 * zero: the gateway never fetches them.
 */
public record AttachmentLimit(long maxBytes) {

    public static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;

    public AttachmentLimit {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("the attachment size limit must be positive");
        }
    }

    public void check(ChatCompletionRequest request) {
        long total = Attachment.totalBytes(request);
        if (total > maxBytes) {
            throw new AttachmentsTooLargeException(total, maxBytes);
        }
    }
}
