package com.aether.gateway.proxy.config;

import com.aether.gateway.router.routing.ProviderBaseUrlValidator;
import com.aether.gateway.router.routing.SsrfProtectionException;

import java.net.URI;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * F9.3 for Vertex service-account {@code token_uri}: require {@code https},
 * an allow-listed host (default {@code oauth2.googleapis.com}), and the same
 * private/reserved-address check used for provider base URLs.
 */
final class VertexTokenUriValidator {

    static final String DEFAULT_HOST = "oauth2.googleapis.com";

    private final Set<String> allowedHosts;
    private final ProviderBaseUrlValidator ssrf = new ProviderBaseUrlValidator();

    VertexTokenUriValidator(Collection<String> allowedHosts) {
        Set<String> hosts = normalize(allowedHosts);
        this.allowedHosts = hosts.isEmpty() ? Set.of(DEFAULT_HOST) : Set.copyOf(hosts);
    }

    static VertexTokenUriValidator defaults() {
        return new VertexTokenUriValidator(List.of(DEFAULT_HOST));
    }

    static VertexTokenUriValidator fromCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return defaults();
        }
        return new VertexTokenUriValidator(Arrays.asList(csv.split(",")));
    }

    void validate(String tokenUri) {
        URI uri;
        try {
            uri = URI.create(tokenUri);
        } catch (IllegalArgumentException e) {
            throw new SsrfProtectionException(
                    "Vertex service-account token_uri is unparseable: " + tokenUri, e);
        }
        if (uri.getScheme() == null || !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new SsrfProtectionException(
                    "Vertex service-account token_uri must use https: " + tokenUri);
        }
        String host = uri.getHost();
        if (host == null) {
            throw new SsrfProtectionException(
                    "Vertex service-account token_uri is unparseable: " + tokenUri);
        }
        if (!allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new SsrfProtectionException(
                    "Vertex service-account token_uri host is not allow-listed: " + host
                            + " (allowed: " + String.join(", ", allowedHosts) + ")");
        }
        ssrf.validate("vertex-token", tokenUri);
    }

    private static Set<String> normalize(Collection<String> hosts) {
        if (hosts == null) {
            return Set.of();
        }
        return hosts.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
