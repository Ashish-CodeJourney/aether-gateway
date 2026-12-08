package com.aether.gateway.core.domain;

/** Surfaces as a 413 with {@link #ERROR_CODE}, before any provider call. */
public class AttachmentsTooLargeException extends RuntimeException {

    public static final String ERROR_CODE = "attachments_too_large";

    public AttachmentsTooLargeException(long totalBytes, long maxBytes) {
        super("Attachments total " + totalBytes + " bytes, over this gateway's limit of " + maxBytes
                + " bytes per request (aether.attachments.max-bytes)");
    }
}
