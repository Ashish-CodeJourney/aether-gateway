package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.ProviderDefinition;

/**
 * {@code type} selects which {@link com.aether.gateway.core.port.ProviderAdapter}
 * implementation is wired up (Phase 12/M9: "mock", "ollama", "groq",
 * "gemini", "openai-compatible") and defaults to "mock" for
 * backward-compatible routing.yaml files that predate real providers.
 * {@code apiKeyEnvVar} carries the *name* of an environment variable to
 * read the real credential from, never the credential itself (F9.2) -
 * this parser stays a pure function over YAML text with no environment
 * access; resolving the named variable to an actual key happens where
 * adapters are wired up (a Spring bean factory method), not here.
 * {@code credentialsRef} (issue #115) instead names an encrypted
 * credential stored through the admin API; at most one of the two is set.
 * {@code timeouts} (issue #193) holds the limits of the provider's
 * {@code timeouts:} block and what the routes through it ask for.
 */
public record ProviderConfig(String name, String baseUrl, String type, String apiKeyEnvVar, CloudSettings cloud,
                             String credentialsRef, AzureSettings azure, ProviderTimeouts timeouts) implements ProviderDefinition {

    public ProviderConfig {
        azure = azure == null ? AzureSettings.NONE : azure;
        timeouts = timeouts == null ? ProviderTimeouts.NONE : timeouts;
    }

    public ProviderConfig(String name, String baseUrl, String type, String apiKeyEnvVar, CloudSettings cloud,
                          String credentialsRef, AzureSettings azure) {
        this(name, baseUrl, type, apiKeyEnvVar, cloud, credentialsRef, azure, ProviderTimeouts.NONE);
    }

    public ProviderConfig(String name, String baseUrl, String type, String apiKeyEnvVar, CloudSettings cloud,
                          String credentialsRef) {
        this(name, baseUrl, type, apiKeyEnvVar, cloud, credentialsRef, AzureSettings.NONE);
    }

    public ProviderConfig(String name, String baseUrl, String type, String apiKeyEnvVar, CloudSettings cloud) {
        this(name, baseUrl, type, apiKeyEnvVar, cloud, null);
    }

    public ProviderConfig(String name, String baseUrl, String type, String apiKeyEnvVar) {
        this(name, baseUrl, type, apiKeyEnvVar, CloudSettings.NONE);
    }

    public ProviderConfig(String name, String baseUrl) {
        this(name, baseUrl, "mock", null);
    }

    /** Issue #193: the same provider with the limits its calls are bound by. */
    public ProviderConfig withTimeouts(ProviderTimeouts limits) {
        return new ProviderConfig(name, baseUrl, type, apiKeyEnvVar, cloud, credentialsRef, azure, limits);
    }
}
