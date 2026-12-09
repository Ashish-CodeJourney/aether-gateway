package com.aether.gateway.router.routing;

import java.util.List;
import java.util.Map;

final class CloudProviderDefaults {

    private static final List<String> VERTEX_PUBLISHERS = List.of("anthropic", "google");

    private static final List<String> CREDENTIAL_MODES = List.of(CloudSettings.STATIC, CloudSettings.DEFAULT_CHAIN);

    private CloudProviderDefaults() {
    }

    static CloudSettings cloudSettings(String providerName, String type, Map<String, Object> providerMap) {
        return switch (type) {
            case "bedrock", "bedrock-converse" -> new CloudSettings(
                    required(providerName, providerMap, "region"),
                    null,
                    (String) providerMap.getOrDefault("awsAccessKeyIdEnvVar", "AWS_ACCESS_KEY_ID"),
                    (String) providerMap.getOrDefault("awsSecretAccessKeyEnvVar", "AWS_SECRET_ACCESS_KEY"),
                    (String) providerMap.getOrDefault("awsSessionTokenEnvVar", "AWS_SESSION_TOKEN"),
                    null,
                    null,
                    credentialsMode(providerName, providerMap),
                    (String) providerMap.get("batchStorageUri"),
                    (String) providerMap.get("batchRoleArn"));
            case "vertex" -> new CloudSettings(
                    required(providerName, providerMap, "region"),
                    required(providerName, providerMap, "project"),
                    null,
                    null,
                    null,
                    (String) providerMap.get("serviceAccountEnvVar"),
                    vertexPublisher(providerName, providerMap),
                    credentialsMode(providerName, providerMap),
                    (String) providerMap.get("batchBucket"));
            default -> CloudSettings.NONE;
        };
    }

    static String baseUrl(String type, String region) {
        return switch (type) {
            case "bedrock", "bedrock-converse" -> "https://bedrock-runtime." + region + ".amazonaws.com";
            case "vertex" -> "global".equals(region)
                    ? "https://aiplatform.googleapis.com"
                    : "https://" + region + "-aiplatform.googleapis.com";
            default -> null;
        };
    }

    private static String vertexPublisher(String providerName, Map<String, Object> providerMap) {
        Object publisher = providerMap.getOrDefault("publisher", "anthropic");
        if (!VERTEX_PUBLISHERS.contains(publisher)) {
            throw new IllegalArgumentException("Provider '" + providerName + "' has unknown publisher '" + publisher
                    + "'; expected one of " + VERTEX_PUBLISHERS);
        }
        return (String) publisher;
    }

    private static String credentialsMode(String providerName, Map<String, Object> providerMap) {
        Object mode = providerMap.getOrDefault("credentials", CloudSettings.STATIC);
        if (!CREDENTIAL_MODES.contains(mode)) {
            throw new IllegalArgumentException("Provider '" + providerName + "' has unknown credentials '" + mode
                    + "'; expected one of " + CREDENTIAL_MODES);
        }
        return (String) mode;
    }

    private static String required(String providerName, Map<String, Object> providerMap, String key) {
        Object value = providerMap.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("Provider '" + providerName + "' of this type requires '" + key + "'");
        }
        return text;
    }
}
