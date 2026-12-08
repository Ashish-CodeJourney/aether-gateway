package com.aether.gateway.providers.vertex;

import java.util.Locale;

public enum VertexPublisher {
    ANTHROPIC,
    GOOGLE;

    public static VertexPublisher fromName(String name) {
        return name == null ? ANTHROPIC : valueOf(name.toUpperCase(Locale.ROOT));
    }

    String pathSegment() {
        return name().toLowerCase(Locale.ROOT);
    }
}
