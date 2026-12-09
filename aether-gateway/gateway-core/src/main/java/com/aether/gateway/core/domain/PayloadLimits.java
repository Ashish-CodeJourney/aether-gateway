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
 * <p>Tool results ({@code role: "tool"} messages) are the only bulky
 * content the request model carries today. Image parts join the same
 * trim-then-check pass once the request model can represent them.
 */
public record PayloadLimits(Integer maxToolResultBytes, Integer maxMessages, OverLimitAction action, int keepRecentTurns) {

    public enum OverLimitAction { REJECT, TRIM }

    public static final PayloadLimits NONE = new PayloadLimits(null, null, OverLimitAction.REJECT, 0);

    public PayloadLimits {
        if (maxToolResultBytes != null && maxToolResultBytes < 0) {
            throw new IllegalArgumentException("maxToolResultBytes must not be negative");
        }
        if (maxMessages != null && maxMessages < 1) {
            throw new IllegalArgumentException("maxMessages must be at least 1");
        }
        if (keepRecentTurns < 0) {
            throw new IllegalArgumentException("keepRecentTurns must not be negative");
        }
        action = action == null ? OverLimitAction.REJECT : action;
    }

    public static String placeholderFor(long originalBytes) {
        return "[trimmed by gateway: " + originalBytes + " bytes]";
    }

    public PayloadOutcome apply(ChatCompletionRequest request) {
        if (maxMessages != null && request.messages().size() > maxMessages) {
            return new PayloadOutcome.Exceeded("too_many_messages",
                    "messages must not exceed " + maxMessages + " for this API key (got " + request.messages().size() + ")");
        }
        PayloadOutcome.Within trimmed = action == OverLimitAction.TRIM ? trim(request) : new PayloadOutcome.Within(request, 0);
        return oversizedToolResult(trimmed.request())
                .<PayloadOutcome>map(bytes -> new PayloadOutcome.Exceeded("tool_result_too_large",
                        "a tool result of " + bytes + " bytes exceeds this API key's limit of " + maxToolResultBytes + " bytes"))
                .orElse(trimmed);
    }

    private Optional<Integer> oversizedToolResult(ChatCompletionRequest request) {
        if (maxToolResultBytes == null) {
            return Optional.empty();
        }
        return request.messages().stream()
                .filter(PayloadLimits::isToolResult)
                .map(PayloadLimits::bytesOf)
                .filter(bytes -> bytes > maxToolResultBytes)
                .findFirst();
    }

    private PayloadOutcome.Within trim(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages();
        int firstKept = firstKeptIndex(messages);
        List<ChatMessage> result = IntStream.range(0, messages.size())
                .mapToObj(i -> i < firstKept ? trimmedIfBulky(messages.get(i)) : messages.get(i))
                .toList();
        long trimmedBytes = IntStream.range(0, messages.size())
                .mapToLong(i -> bytesOf(messages.get(i)) - bytesOf(result.get(i)))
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

    private static ChatMessage trimmedIfBulky(ChatMessage message) {
        if (!isToolResult(message)) {
            return message;
        }
        int bytes = bytesOf(message);
        String placeholder = placeholderFor(bytes);
        if (placeholder.length() >= bytes) {
            return message;
        }
        return new ChatMessage(message.role(), placeholder, message.toolCalls(), message.toolCallId(),
                message.cacheControl(), message.thinkingBlocks(), message.attachments());
    }

    private static boolean isToolResult(ChatMessage message) {
        return "tool".equals(message.role());
    }

    private static int bytesOf(ChatMessage message) {
        return message.content().getBytes(StandardCharsets.UTF_8).length;
    }
}
