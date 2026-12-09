package com.aether.gateway.providers.vertex;

import java.net.URI;

/**
 * {@code batchBucket} is the Cloud Storage bucket batch prediction input
 * and output go through (issue #26); without one the provider offers no
 * batch API. {@code storageBaseUrl} is the Cloud Storage JSON API root.
 */
public record VertexSettings(String providerName, String baseUrl, String project, String region, int defaultMaxTokens,
                             VertexPublisher publisher, String batchBucket, String storageBaseUrl) {

    public static final String STORAGE_BASE_URL = "https://storage.googleapis.com";

    public VertexSettings {
        if (defaultMaxTokens < 1) {
            throw new IllegalArgumentException("defaultMaxTokens must be at least 1, was " + defaultMaxTokens);
        }
        publisher = publisher == null ? VertexPublisher.ANTHROPIC : publisher;
        baseUrl = trimSlash(baseUrl);
        storageBaseUrl = trimSlash(storageBaseUrl == null ? STORAGE_BASE_URL : storageBaseUrl);
        batchBucket = batchBucket == null || batchBucket.isBlank() ? null : batchBucket;
    }

    public VertexSettings(String providerName, String baseUrl, String project, String region, int defaultMaxTokens,
                          VertexPublisher publisher) {
        this(providerName, baseUrl, project, region, defaultMaxTokens, publisher, null, null);
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    URI apiUri(String path) {
        return URI.create(baseUrl + "/v1/" + path);
    }

    String locationPath() {
        return "projects/" + project + "/locations/" + region;
    }

    public VertexSettings(String providerName, String baseUrl, String project, String region, int defaultMaxTokens) {
        this(providerName, baseUrl, project, region, defaultMaxTokens, VertexPublisher.ANTHROPIC);
    }

    URI modelUri(String model, String method) {
        return URI.create(baseUrl + "/v1/projects/" + project + "/locations/" + region
                + "/publishers/" + publisher.pathSegment() + "/models/" + model + ":" + method);
    }
}
