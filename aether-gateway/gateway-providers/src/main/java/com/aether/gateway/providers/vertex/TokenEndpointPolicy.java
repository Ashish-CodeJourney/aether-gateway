package com.aether.gateway.providers.vertex;

import java.net.URI;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public record TokenEndpointPolicy(Set<String> allowedHosts) {

    public static final String SETTING = "AETHER_VERTEX_TOKEN_HOSTS";
    private static final String GOOGLE_TOKEN_HOST = "oauth2.googleapis.com";

    public TokenEndpointPolicy {
        allowedHosts = Set.copyOf(allowedHosts);
    }

    public static TokenEndpointPolicy defaults() {
        return allowing(Set.of(GOOGLE_TOKEN_HOST));
    }

    public static TokenEndpointPolicy allowing(Set<String> hosts) {
        return new TokenEndpointPolicy(hosts);
    }

    public static TokenEndpointPolicy fromSetting(String commaSeparatedHosts) {
        Set<String> extra = Stream.of(commaSeparatedHosts == null ? "" : commaSeparatedHosts)
                .flatMap(value -> Stream.of(value.split(",")))
                .map(String::strip)
                .collect(Collectors.toSet());
        return allowing(Stream.concat(extra.stream(), Stream.of(GOOGLE_TOKEN_HOST)).collect(Collectors.toSet()));
    }

    public void check(String tokenUri) {
        URI uri = parse(tokenUri);
        if (!"https".equals(uri.getScheme())) {
            throw new IllegalArgumentException("Vertex service account token_uri must use https: " + tokenUri);
        }
        if (uri.getHost() == null || !allowedHosts.contains(uri.getHost())) {
            throw new IllegalArgumentException("Vertex service account token_uri host " + uri.getHost()
                    + " is not allowed; add it to " + SETTING + " to trust it");
        }
    }

    private static URI parse(String tokenUri) {
        try {
            return URI.create(tokenUri);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Vertex service account token_uri is not a valid URI: " + tokenUri, e);
        }
    }
}
