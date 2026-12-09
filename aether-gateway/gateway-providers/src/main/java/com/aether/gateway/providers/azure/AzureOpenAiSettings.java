package com.aether.gateway.providers.azure;

import java.util.Map;

/**
 * Issue #59: where an {@code azure-openai} provider sends its requests.
 * With an {@code apiVersion} the gateway calls the classic deployment URL,
 * {@code /openai/deployments/{deployment}/...?api-version=...}; without one
 * it calls the version-less {@code /openai/v1/...} endpoint. The deployment
 * is the chain member's model mapped through {@code deployments}, or the
 * model itself when it has no mapping.
 */
public record AzureOpenAiSettings(String providerName, String baseUrl, String apiVersion, Map<String, String> deployments) {

    public AzureOpenAiSettings {
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        apiVersion = apiVersion == null || apiVersion.isBlank() ? null : apiVersion;
        deployments = deployments == null ? Map.of() : Map.copyOf(deployments);
    }

    public String deploymentFor(String model) {
        return deployments.getOrDefault(model, model);
    }

    boolean usesV1Endpoint() {
        return apiVersion == null;
    }
}
