package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.sigv4.AwsCredentialsProvider;

/** {@code batch} is optional: without it (or with it incomplete) the adapter offers no batch API. */
public record BedrockSettings(String providerName, String baseUrl, String region, AwsCredentialsProvider credentials, int defaultMaxTokens,
                              BedrockBatchSettings batch) {

    public BedrockSettings {
        if (defaultMaxTokens < 1) {
            throw new IllegalArgumentException("defaultMaxTokens must be at least 1, was " + defaultMaxTokens);
        }
        credentials = credentials == null ? AwsCredentialsProvider.fixed(null) : credentials;
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public BedrockSettings(String providerName, String baseUrl, String region, AwsCredentialsProvider credentials, int defaultMaxTokens) {
        this(providerName, baseUrl, region, credentials, defaultMaxTokens, null);
    }

    boolean batchConfigured() {
        return batch != null && batch.configured();
    }
}
