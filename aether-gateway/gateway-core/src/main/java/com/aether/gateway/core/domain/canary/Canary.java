package com.aether.gateway.core.domain.canary;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * Issue #114: a random per-request marker placed in the system prompt as an HTML comment.
 * It lives only in memory for the request; a response containing its token has revealed the system prompt.
 */
public record Canary(String token) {

    private static final SecureRandom RANDOM = new SecureRandom();

    public Canary {
        if (token == null || token.length() < 8) {
            throw new IllegalArgumentException("a canary token must be at least 8 characters");
        }
    }

    public static Canary random() {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return new Canary("aether-canary-" + HexFormat.of().formatHex(bytes));
    }

    public String marker() {
        return "<!-- " + token + " -->";
    }

    public ChatCompletionRequest injectInto(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.messages();
        ChatMessage first = messages.getFirst();
        List<ChatMessage> injected = !"system".equals(first.role())
                ? Stream.concat(Stream.of(new ChatMessage("system", marker())), messages.stream()).toList()
                : first.cacheControl() != null
                ? Stream.concat(Stream.of(first, new ChatMessage("system", marker())), messages.stream().skip(1)).toList()
                : Stream.concat(Stream.of(withContent(first, first.content() + "\n" + marker())), messages.stream().skip(1)).toList();
        return new ChatCompletionRequest(request.model(), injected, request.stream(), request.temperature(), request.tools(),
                request.toolChoice(), request.thinking(), request.options(), request.responseFormat(), request.attribution(),
                request.toolResultFlags(), request.cacheTemplate());
    }

    private static ChatMessage withContent(ChatMessage message, String content) {
        return new ChatMessage(message.role(), content, message.toolCalls(), message.toolCallId(), message.cacheControl(),
                message.thinkingBlocks(), message.attachments());
    }

    public boolean leakedIn(String text) {
        return text != null && text.contains(token);
    }

    public String strip(String text) {
        return text == null ? null : text.replace(marker(), "").replace(token, "");
    }

    public Scanner scanner() {
        return new Scanner(token);
    }

    /** Scans a stream's deltas incrementally, so a token split across chunks is still found. Not thread-safe; one per stream. */
    public static final class Scanner {
        private final String token;
        private String tail = "";
        private boolean leaked;

        private Scanner(String token) {
            this.token = token;
        }

        public boolean feed(String delta) {
            if (leaked || delta == null || delta.isEmpty()) {
                return leaked;
            }
            String window = tail + delta;
            leaked = window.contains(token);
            tail = window.substring(Math.max(0, window.length() - (token.length() - 1)));
            return leaked;
        }

        public boolean leaked() {
            return leaked;
        }
    }
}
