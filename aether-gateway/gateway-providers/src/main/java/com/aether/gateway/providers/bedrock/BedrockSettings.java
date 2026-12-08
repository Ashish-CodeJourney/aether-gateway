package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.sigv4.AwsCredentials;

public record BedrockSettings(String providerName, String baseUrl, String region, AwsCredentials credentials, int defaultMaxTokens) {

    public BedrockSettings {
        if (defaultMaxTokens < 1) {
            throw new IllegalArgumentException("defaultMaxTokens must be at least 1, was " + defaultMaxTokens);
        }
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
