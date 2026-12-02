package com.aether.gateway.proxy.config;

import java.util.Collection;
import java.util.List;

/**
 * Stub: real https / allow-list / SSRF checks land in the follow-up commit.
 * Present so the failing tests compile and run against a no-op validator.
 */
final class VertexTokenUriValidator {

    VertexTokenUriValidator(Collection<String> allowedHosts) {
    }

    static VertexTokenUriValidator defaults() {
        return new VertexTokenUriValidator(List.of("oauth2.googleapis.com"));
    }

    void validate(String tokenUri) {
    }
}
