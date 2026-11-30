package com.aether.gateway.core.domain;

public record CacheControl(String type, String ttl) {

    public static final CacheControl EPHEMERAL = new CacheControl("ephemeral", null);

    public CacheControl {
        type = type == null || type.isBlank() ? "ephemeral" : type;
    }
}
