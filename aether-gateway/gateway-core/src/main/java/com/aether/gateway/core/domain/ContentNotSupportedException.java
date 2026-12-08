package com.aether.gateway.core.domain;

/**
 * Thrown on the streaming path when the provider chosen for a request
 * cannot accept one of its attachments (for example a document, or an
 * image given only by URL, on a provider that takes inline images only).
 * Dropping the attachment would answer a different question, so the
 * request fails as a plain 400 before any bytes are sent. The
 * non-streaming path reports the same condition as a non-retryable
 * {@code ProviderError} with {@link #ERROR_CODE}, which ends the chain walk.
 */
public class ContentNotSupportedException extends IllegalArgumentException {

    public static final String ERROR_CODE = "content_not_supported";

    public ContentNotSupportedException(String providerName, String content) {
        super(messageFor(providerName, content));
    }

    public static String messageFor(String providerName, String content) {
        return "Provider '" + providerName + "' does not accept " + content
                + "; route this model to a provider that does, or remove them from the request";
    }

    public static ProviderResponse.ProviderError asProviderError(String providerName, String content) {
        return new ProviderResponse.ProviderError(ERROR_CODE, messageFor(providerName, content), 400, false);
    }
}
