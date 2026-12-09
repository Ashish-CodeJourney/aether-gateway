package com.aether.gateway.providers.azure;

/**
 * Which credential an {@code azure-openai} provider uses, and the names of
 * the environment variables Entra ID client credentials are read from
 * (never the values themselves).
 */
public record AzureAuthSettings(String mode, String tenantIdEnvVar, String clientIdEnvVar, String clientSecretEnvVar) {

    public static final String API_KEY = "api-key";
    public static final String CLIENT_SECRET = "client-secret";
    public static final String MANAGED_IDENTITY = "managed-identity";
}
