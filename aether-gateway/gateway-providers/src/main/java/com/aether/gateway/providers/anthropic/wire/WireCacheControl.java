package com.aether.gateway.providers.anthropic.wire;

import com.aether.gateway.core.domain.CacheControl;

public record WireCacheControl(String type, String ttl) {

    public static WireCacheControl from(CacheControl marker) {
        return marker == null ? null : new WireCacheControl(marker.type(), marker.ttl());
    }
}
