package com.aether.gateway.core.domain;

public record ThinkingBlock(String type, String thinking, String signature, String data) {

    public static ThinkingBlock thinking(String thinking, String signature) {
        return new ThinkingBlock("thinking", thinking, signature, null);
    }

    public static ThinkingBlock redacted(String data) {
        return new ThinkingBlock("redacted_thinking", null, null, data);
    }

    public boolean isRedacted() {
        return "redacted_thinking".equals(type);
    }
}
