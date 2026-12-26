package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.ProviderDefinition;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Issue #59: the routing.yaml settings of an {@code azure-openai} provider.
 * {@code apiVersion} selects the deployment URL (absent: the
 * {@code /openai/v1/} endpoint); {@code deployments} maps a chain member's
 * model to its deployment name. {@code credentials} is {@code api-key}
 * (the default), {@code client-secret} (Microsoft Entra ID client
 * credentials read from the three named env vars) or
 * {@code managed-identity}.
 */
public record AzureSettings(String apiVersion, Map<String, String> deployments, String credentials,
                            String tenantIdEnvVar, String clientIdEnvVar, String clientSecretEnvVar)
        implements ProviderDefinition.Azure {

    public static final String TYPE = "azure-openai";
    public static final String API_KEY = "api-key";
    public static final String CLIENT_SECRET = "client-secret";
    public static final String MANAGED_IDENTITY = "managed-identity";
    public static final String DEFAULT_API_KEY_ENV_VAR = "AZURE_OPENAI_API_KEY";

    public static final AzureSettings NONE = new AzureSettings(null, Map.of(), null, null, null, null);

    private static final List<String> CREDENTIAL_MODES = List.of(API_KEY, CLIENT_SECRET, MANAGED_IDENTITY);
    private static final Pattern RESOURCE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,62}");

    public AzureSettings {
        deployments = deployments == null ? Map.of() : Map.copyOf(deployments);
    }

    public boolean usesApiKey() {
        return API_KEY.equals(credentials);
    }

    @SuppressWarnings("unchecked")
    static AzureSettings parse(String providerName, String type, Map<String, Object> providerMap) {
        if (!TYPE.equals(type)) {
            return NONE;
        }
        Object mode = providerMap.getOrDefault("credentials", API_KEY);
        if (!CREDENTIAL_MODES.contains(mode)) {
            throw new IllegalArgumentException("Provider '" + providerName + "' has unknown credentials '" + mode
                    + "'; expected one of " + CREDENTIAL_MODES);
        }
        Object apiVersion = providerMap.get("apiVersion");
        return new AzureSettings(
                apiVersion == null ? null : String.valueOf(apiVersion),
                (Map<String, String>) providerMap.getOrDefault("deployments", Map.of()),
                (String) mode,
                (String) providerMap.getOrDefault("tenantIdEnvVar", "AZURE_TENANT_ID"),
                (String) providerMap.getOrDefault("clientIdEnvVar", "AZURE_CLIENT_ID"),
                (String) providerMap.getOrDefault("clientSecretEnvVar", "AZURE_CLIENT_SECRET"));
    }

    static String baseUrl(String providerName, Map<String, Object> providerMap) {
        Object endpoint = providerMap.get("endpoint");
        if (endpoint instanceof String url && !url.isBlank()) {
            return url;
        }
        Object resource = providerMap.get("resource");
        if (resource instanceof String name && !name.isBlank()) {
            if (!RESOURCE_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("Provider '" + providerName + "' has an invalid Azure resource name '" + name
                        + "'; use the resource name only, or set endpoint to the full URL");
            }
            return "https://" + name + ".openai.azure.com";
        }
        if (providerMap.containsKey("baseUrl")) {
            return (String) providerMap.get("baseUrl");
        }
        throw new IllegalArgumentException("Provider '" + providerName + "' of type azure-openai requires 'resource' or 'endpoint'");
    }
}
