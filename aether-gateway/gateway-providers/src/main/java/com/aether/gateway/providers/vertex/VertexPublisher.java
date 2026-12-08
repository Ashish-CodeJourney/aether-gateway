package com.aether.gateway.providers.vertex;

public enum VertexPublisher {
    ANTHROPIC,
    GOOGLE;

    public static VertexPublisher fromName(String name) {
        return ANTHROPIC;
    }
}
