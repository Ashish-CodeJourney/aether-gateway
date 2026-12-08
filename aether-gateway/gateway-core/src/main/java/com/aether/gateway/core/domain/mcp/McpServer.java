package com.aether.gateway.core.domain.mcp;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public record McpServer(String name, String url, String credentialEnv, Instant createdAt) {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,62}");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Z_][A-Z0-9_]{0,127}");
    private static final Set<String> SCHEMES = Set.of("http", "https");

    public McpServer {
        if (!isValidName(name)) {
            throw new IllegalArgumentException(
                    "name must be 1-63 lowercase letters, digits, '-' or '_', starting with a letter or digit");
        }
        if (!isAbsoluteHttpUrl(url)) {
            throw new IllegalArgumentException("url must be an absolute http or https URL");
        }
        credentialEnv = credentialEnv == null || credentialEnv.isBlank() ? null : credentialEnv;
        if (credentialEnv != null && !ENV_NAME.matcher(credentialEnv).matches()) {
            throw new IllegalArgumentException(
                    "credential_env must be the NAME of an environment variable (for example GITHUB_MCP_TOKEN), never the secret itself");
        }
    }

    public static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public Optional<String> credentialEnvName() {
        return Optional.ofNullable(credentialEnv);
    }

    private static boolean isAbsoluteHttpUrl(String url) {
        if (url == null) {
            return false;
        }
        try {
            URI uri = new URI(url);
            return uri.getScheme() != null && SCHEMES.contains(uri.getScheme().toLowerCase()) && uri.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
