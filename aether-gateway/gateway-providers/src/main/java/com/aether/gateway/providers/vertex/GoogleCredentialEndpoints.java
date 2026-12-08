package com.aether.gateway.providers.vertex;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Where Google credentials are fetched from. The metadata server is a
 * link-local address reachable only through this type, never as a
 * provider base URL; every OAuth token URL read from a credentials file
 * goes through {@code tokenUrlCheck} before it is called.
 */
public record GoogleCredentialEndpoints(String metadataBase, Consumer<String> tokenUrlCheck) {

    public static final String GCE_METADATA_BASE = "http://metadata.google.internal";

    public static GoogleCredentialEndpoints google(TokenEndpointPolicy policy) {
        return new GoogleCredentialEndpoints(GCE_METADATA_BASE, policy::check);
    }

    public static GoogleCredentialEndpoints fromEnvironment(Map<String, String> env, TokenEndpointPolicy policy) {
        String host = env.get("GCE_METADATA_HOST");
        String base = host == null || host.isBlank() ? GCE_METADATA_BASE : "http://" + host.strip();
        return new GoogleCredentialEndpoints(base, policy::check);
    }
}
