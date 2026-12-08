package com.aether.gateway.core.domain;

/**
 * The refusal an adapter returns when the provider cannot accept one of a
 * request's attachments (for example a document, or an attachment given
 * only by URL, on a provider that takes inline data only). Dropping the
 * attachment would answer a different question, so the request fails as a
 * non-retryable 400, which ends the chain walk rather than failing over:
 * {@link #asProviderError} on the non-streaming path, {@link #asStreamError}
 * before any bytes on the streaming one.
 */
public final class ContentNotSupported {

    public static final String ERROR_CODE = "content_not_supported";

    private ContentNotSupported() {
    }

    public static String messageFor(String providerName, String content) {
        return "Provider '" + providerName + "' does not accept " + content
                + "; route this model to a provider that does, or remove them from the request";
    }

    public static ProviderResponse.ProviderError asProviderError(String providerName, String content) {
        return new ProviderResponse.ProviderError(ERROR_CODE, messageFor(providerName, content), 400, false);
    }

    public static ProviderStreamException asStreamError(String providerName, String content) {
        return new ProviderStreamException(400, ERROR_CODE, messageFor(providerName, content), false);
    }
}
