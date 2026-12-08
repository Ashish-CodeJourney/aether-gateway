package com.aether.gateway.core.domain;

/**
 * A non-text content part of a message: an image or a document (PDF),
 * carried either inline as base64 {@code data} with its {@code mediaType},
 * or as a remote {@code url} the provider fetches itself. Client data URLs
 * ({@code data:<type>;base64,<data>}) are normalised to the inline form so
 * every adapter sees one shape.
 */
public record Attachment(Kind kind, String mediaType, String data, String url) {

    public enum Kind { IMAGE, DOCUMENT }

    private static final String DATA_URL_PREFIX = "data:";
    private static final String BASE64_MARKER = ";base64,";

    public Attachment {
        if (kind == null) {
            throw new IllegalArgumentException("attachment kind must not be null");
        }
        boolean hasData = data != null && !data.isEmpty();
        boolean hasUrl = url != null && !url.isBlank();
        if (hasData == hasUrl) {
            throw new IllegalArgumentException("an attachment carries either inline data or a url");
        }
        if (hasData && (mediaType == null || mediaType.isBlank())) {
            throw new IllegalArgumentException("inline attachment data needs a media type");
        }
    }

    public static Attachment inline(Kind kind, String mediaType, String base64Data) {
        return new Attachment(kind, mediaType, base64Data, null);
    }

    public static Attachment fromUrl(Kind kind, String url) {
        if (url != null && url.startsWith(DATA_URL_PREFIX) && url.contains(BASE64_MARKER)) {
            int marker = url.indexOf(BASE64_MARKER);
            return inline(kind, url.substring(DATA_URL_PREFIX.length(), marker), url.substring(marker + BASE64_MARKER.length()));
        }
        return new Attachment(kind, null, null, url);
    }

    public boolean isInline() {
        return data != null;
    }

    public long sizeBytes() {
        if (!isInline()) {
            return 0;
        }
        int padding = data.endsWith("==") ? 2 : data.endsWith("=") ? 1 : 0;
        return (long) data.length() * 3 / 4 - padding;
    }

    public String toDataUrl() {
        return isInline() ? DATA_URL_PREFIX + mediaType + BASE64_MARKER + data : url;
    }

    public static long totalBytes(ChatCompletionRequest request) {
        return request.messages().stream()
                .flatMap(message -> message.attachments().stream())
                .mapToLong(Attachment::sizeBytes)
                .sum();
    }

    public static boolean anyIn(ChatCompletionRequest request) {
        return request.messages().stream().anyMatch(message -> !message.attachments().isEmpty());
    }
}
