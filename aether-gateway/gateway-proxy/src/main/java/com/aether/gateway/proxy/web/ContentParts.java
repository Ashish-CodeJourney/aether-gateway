package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.Attachment;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Optional;

/**
 * Reads image and document parts out of a content array in any client
 * dialect: Chat Completions ({@code image_url}, {@code file}), Anthropic
 * Messages ({@code image}, {@code document} with a {@code base64} or
 * {@code url} source) and Responses ({@code input_image},
 * {@code input_file}). Text parts are left to the caller.
 */
public final class ContentParts {

    private ContentParts() {
    }

    public static List<Attachment> attachments(JsonNode content) {
        if (content == null || !content.isArray()) {
            return List.of();
        }
        return content.valueStream().map(ContentParts::attachment).flatMap(Optional::stream).toList();
    }

    private static Optional<Attachment> attachment(JsonNode part) {
        String type = part.path("type").asString("");
        return switch (type) {
            case "image_url" -> url(Attachment.Kind.IMAGE, part.path("image_url").isObject()
                    ? part.path("image_url").path("url") : part.path("image_url"));
            case "input_image" -> url(Attachment.Kind.IMAGE, part.path("image_url"));
            case "file" -> url(Attachment.Kind.DOCUMENT, part.path("file").path("file_data"));
            case "input_file" -> url(Attachment.Kind.DOCUMENT, part.hasNonNull("file_data") ? part.path("file_data") : part.path("file_url"));
            case "image" -> source(Attachment.Kind.IMAGE, part.path("source"));
            case "document" -> source(Attachment.Kind.DOCUMENT, part.path("source"));
            default -> Optional.empty();
        };
    }

    private static Optional<Attachment> url(Attachment.Kind kind, JsonNode url) {
        String value = url.asString("");
        if (value.isBlank()) {
            throw new IllegalArgumentException("an " + kind.name().toLowerCase(java.util.Locale.ROOT) + " part needs a url or data");
        }
        return Optional.of(Attachment.fromUrl(kind, value));
    }

    private static Attachment inline(Attachment.Kind kind, String data, JsonNode source) {
        return Attachment.inline(kind, sourceText(kind, source, "media_type"), data);
    }

    private static String sourceText(Attachment.Kind kind, JsonNode source, String field) {
        String value = source.path(field).asString("");
        if (value.isBlank()) {
            throw new IllegalArgumentException("an " + kind.name().toLowerCase(java.util.Locale.ROOT) + " part needs source." + field
                    + ", or a source.url with source.type 'url'");
        }
        return value;
    }

    private static Optional<Attachment> source(Attachment.Kind kind, JsonNode source) {
        if ("url".equals(source.path("type").asString(""))) {
            return url(kind, source.path("url"));
        }
        return Optional.of(inline(kind, sourceText(kind, source, "data"), source));
    }
}
