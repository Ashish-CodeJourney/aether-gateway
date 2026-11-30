package com.aether.gateway.providers.anthropic.wire;

public record WireThinking(String type, int budgetTokens) {

    public static WireThinking enabled(int budgetTokens) {
        return new WireThinking("enabled", budgetTokens);
    }
}
