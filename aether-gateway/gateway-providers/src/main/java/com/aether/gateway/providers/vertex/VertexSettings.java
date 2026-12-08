package com.aether.gateway.providers.vertex;

import java.net.URI;

public record VertexSettings(String providerName, String baseUrl, String project, String region, int defaultMaxTokens, VertexPublisher publisher) {

    public VertexSettings {
        if (defaultMaxTokens < 1) {
            throw new IllegalArgumentException("defaultMaxTokens must be at least 1, was " + defaultMaxTokens);
        }
        publisher = publisher == null ? VertexPublisher.ANTHROPIC : publisher;
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public VertexSettings(String providerName, String baseUrl, String project, String region, int defaultMaxTokens) {
        this(providerName, baseUrl, project, region, defaultMaxTokens, VertexPublisher.ANTHROPIC);
    }

    URI modelUri(String model, String method) {
        return URI.create(baseUrl + "/v1/projects/" + project + "/locations/" + region
                + "/publishers/" + publisher.pathSegment() + "/models/" + model + ":" + method);
    }
}
