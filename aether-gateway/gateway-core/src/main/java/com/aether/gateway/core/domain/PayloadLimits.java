package com.aether.gateway.core.domain;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Issue #35: per-key bounds on how bulky an agent conversation may get.
 * A {@code null} limit means "no limit". In {@link OverLimitAction#TRIM}
 * mode, bulky content older than the last {@code keepRecentTurns} user
 * turns is replaced with a short placeholder before any limit is checked;
 * whatever is still over a limit afterwards is rejected.
 *
 * <p>Bulky content is tool results ({@code role: "tool"} messages) and,
 * when {@code maxImageBytes} is set, inline image attachments. Images given
 * by URL and documents never count towards the image limit and are never trimmed.
 */
public record PayloadLimits(Integer maxToolResultBytes, Integer maxMessages, OverLimitAction action, int keepRecentTurns, Long maxImageBytes) {

    public enum OverLimitAction { REJECT, TRIM }

    /** F9.4: the message ceiling for a key that sets no {@code maxMessages} of its own. */
    public static final int DEFAULT_MAX_MESSAGES = 100;

    public static final PayloadLimits NONE = new PayloadLimits(null, null, OverLimitAction.REJECT, 0);

    public PayloadLimits(Integer maxToolResultBytes, Integer maxMessages, OverLimitAction action, int keepRecentTurns) {
        this(maxToolResultBytes, maxMessages, action, keepRecentTurns, null);
    }

    public PayloadLimits {
        if (maxToolResultBytes != null && maxToolResultBytes < 0) {
            throw new IllegalArgumentException("maxToolResultBytes must not be negative");
        }
        if (maxMessages != null && maxMessages < 1) {
            throw new IllegalArgumentException("maxMessages must be at least 1");
        }
        if (maxImageBytes != null && maxImageBytes < 0) {
            throw new IllegalArgumentException("maxImageBytes must not be negative");
        }
        if (keepRecentTurns < 0) {
            throw new IllegalArgumentException("keepRecentTurns must not be negative");
        }
        action = action == null ? OverLimitAction.REJECT : action;
    }

    public static String placeholderFor(long originalBytes) {
        return "[trimmed by gateway: " + originalBytes + " bytes]";
    }

    public static String imagePlaceholderFor(long originalBytes) {
        return "[image trimmed by gateway: " + originalBytes + " bytes]";
    }

    /** These limits with the message limit (or the default of 100 when unset) lowered to {@code hardMaxMessages}. */
    public PayloadLimits cappedAt(int hardMaxMessages) {
        return new PayloadLimits(maxToolResultBytes, Math.min(effectiveMaxMessages(), hardMaxMessages), action, keepRecentTurns, maxImageBytes);
    }

    private int effectiveMaxMessages() {
        return maxMessages == null ? DEFAULT_MAX_MESSAGES : maxMessages;
    }

    public PayloadOutcome apply(ChatCompletionRequest request) {
        if (request.messages().size() > effectiveMaxMessages()) {
            return new PayloadOutcome.Exceeded("too_many_messages",
                    "messages must not exceed " + effectiveMaxMessages() + " for this API key (got " + request.messages().size() + ")");
        }
        PayloadOutcome.Within trimmed = action == OverLimitAction.TRIM ? trim(request) : new PayloadOutcome.Within(request, 0);
        Optional<PayloadOutcome> overLimit = oversizedToolResult(trimmed.request())
                .<PayloadOutcome>map(bytes -> new PayloadOutcome.Exceeded("tool_result_too_large",
                        "a tool result of " + bytes + " bytes exceeds this API key's limit of " + maxToolResultBytes + " bytes"))
                .or(() -> oversizedImages(trimmed.request())
                        .map(bytes -> new PayloadOutcome.Exceeded("images_too_large",
                                "images of " + bytes + " bytes exceed this API key's limit of " + maxImageBytes + " bytes")));
        return overLimit.orElse(trimmed);
    }

    private Optional<Integer> oversizedToolResult(ChatCompletionRequest request) {
        if (maxToolResultBytes == null) {
            return Optional.empty();
        }
        return request.messages().stream()
                .filter(PayloadLimits::isToolResult)
                .map(PayloadLimits::textBytesOf)
                .filter(bytes -> bytes > maxToolResultBytes)
                .findFirst();
    }

    private Optional<Long> oversizedImages(ChatCompletionRequest request) {
        if (maxImageBytes == null) {
            return Optional.empty();
        }
        long total = request.messages().stream().mapToLong(PayloadLimits::imageBytesOf).sum();
        return total > maxImageBytes ? Optional.of(total) : Optional.empty();
    }

    private PayloadOutcome.Within trim(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages();
        int firstKept = firstKeptIndex(messages);
        List<ChatMessage> result = IntStream.range(0, messages.size())
                .mapToObj(i -> i < firstKept ? imagesTrimmed(toolResultTrimmed(messages.get(i))) : messages.get(i))
                .toList();
        long trimmedBytes = IntStream.range(0, messages.size())
                .mapToLong(i -> bulkOf(messages.get(i)) - bulkOf(result.get(i)))
                .sum();
        if (trimmedBytes == 0) {
            return new PayloadOutcome.Within(request, 0);
        }
        return new PayloadOutcome.Within(new ChatCompletionRequest(request.model(), result, request.stream(), request.temperature(),
                request.tools(), request.toolChoice(), request.thinking(), request.options(), request.responseFormat(), request.attribution()).withCacheTemplate(request.cacheTemplate()), trimmedBytes);
    }

    private int firstKeptIndex(List<ChatMessage> messages) {
        List<Integer> userTurns = IntStream.range(0, messages.size())
                .filter(i -> "user".equals(messages.get(i).role()))
                .boxed()
                .toList();
        if (userTurns.size() < keepRecentTurns) {
            return 0;
        }
        return keepRecentTurns == 0 ? messages.size() : userTurns.get(userTurns.size() - keepRecentTurns);
    }

    private static ChatMessage toolResultTrimmed(ChatMessage message) {
        if (!isToolResult(message)) {
            return message;
        }
        int bytes = textBytesOf(message);
        String placeholder = placeholderFor(bytes);
        if (placeholder.length() >= bytes) {
            return message;
        }
        return new ChatMessage(message.role(), placeholder, message.toolCalls(), message.toolCallId(),
                message.cacheControl(), message.thinkingBlocks(), message.attachments());
    }

    private ChatMessage imagesTrimmed(ChatMessage message) {
        long imageBytes = imageBytesOf(message);
        if (maxImageBytes == null || imageBytes == 0) {
            return message;
        }
        String placeholder = imagePlaceholderFor(imageBytes);
        String content = message.content().isEmpty() ? placeholder : message.content() + "\n" + placeholder;
        List<Attachment> kept = message.attachments().stream().filter(attachment -> !isInlineImage(attachment)).toList();
        return new ChatMessage(message.role(), content, message.toolCalls(), message.toolCallId(),
                message.cacheControl(), message.thinkingBlocks(), kept);
    }

    private static boolean isToolResult(ChatMessage message) {
        return "tool".equals(message.role());
    }

    private static boolean isInlineImage(Attachment attachment) {
        return attachment.kind() == Attachment.Kind.IMAGE && attachment.isInline();
    }

    private static int textBytesOf(ChatMessage message) {
        return message.content().getBytes(StandardCharsets.UTF_8).length;
    }

    private static long imageBytesOf(ChatMessage message) {
        return message.attachments().stream().filter(PayloadLimits::isInlineImage).mapToLong(Attachment::sizeBytes).sum();
    }

    private static long bulkOf(ChatMessage message) {
        return textBytesOf(message) + imageBytesOf(message);
    }
}
