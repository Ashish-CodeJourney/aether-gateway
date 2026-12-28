package com.aether.gateway.core.domain.provider;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * What one built-in provider type needs in routing.yaml -
 * how it gets the address it calls, and the settings a provider of that
 * type cannot be loaded without. Loading validates against these rows
 * and the providers guide prints them, so the two cannot drift.
 *
 * <p>{@code baseUrlPattern} is the default URL itself for
 * {@link BaseUrl#DEFAULT}, the shape of the derived URL for
 * {@link BaseUrl#DERIVED}, and null otherwise.
 *
 * <p>{@code conventionalApiKeyEnvVar} is the vendor's usual key variable,
 * null for a type that has none. For a {@link BaseUrl#DEFAULT} type it is
 * read only when {@code baseUrl} is left out or {@link #isDefaultAddress is
 * the default address}, so a key that happens to be in the environment is
 * never sent to another address the operator typed.
 */
public record ProviderTypeSettings(String type, BaseUrl baseUrl, String baseUrlPattern, List<Required> required,
                                   String conventionalApiKeyEnvVar) {

    public enum BaseUrl {
        /** The operator must name the address: there is no endpoint to assume. */
        REQUIRED,
        /** The vendor has one public endpoint, used when {@code baseUrl} is left out. */
        DEFAULT,
        /** Built from the type's other settings when {@code baseUrl} is left out. */
        DERIVED,
        /** The provider answers in-process and calls nothing. */
        NOT_APPLICABLE
    }

    /** One setting a provider cannot do without; {@code anyOf} lists the keys that each satisfy it. */
    public record Required(List<String> anyOf, String meaning) {

        public Required {
            anyOf = List.copyOf(anyOf);
        }

        public String names() {
            return anyOf.stream().map(key -> "'" + key + "'").collect(Collectors.joining(" or "));
        }

        public boolean satisfiedBy(Map<String, ?> providerSettings) {
            return anyOf.stream()
                    .map(providerSettings::get)
                    .anyMatch(value -> value != null && !String.valueOf(value).isBlank());
        }
    }

    public ProviderTypeSettings {
        required = List.copyOf(required);
    }

    /** A type with no conventional key variable. */
    public ProviderTypeSettings(String type, BaseUrl baseUrl, String baseUrlPattern, List<Required> required) {
        this(type, baseUrl, baseUrlPattern, required, null);
    }

    public Optional<String> defaultApiKeyEnvVar() {
        return Optional.ofNullable(conventionalApiKeyEnvVar);
    }

    public Optional<String> defaultBaseUrl() {
        return baseUrl == BaseUrl.DEFAULT ? Optional.of(baseUrlPattern) : Optional.empty();
    }

    /**
     * Whether a typed {@code baseUrl} names the same address as the
     * type's default: the same scheme, host (in any case), port and path
     * (trailing slashes aside), with no user-info, query or fragment.
     * Anything that does not parse as a URI is a different address.
     */
    public boolean isDefaultAddress(String typed) {
        return typed != null && defaultBaseUrl()
                .flatMap(standard -> Address.of(standard).filter(address -> Address.of(typed).equals(Optional.of(address))))
                .isPresent();
    }

    private record Address(String scheme, String host, int port, String path) {

        static Optional<Address> of(String url) {
            URI uri;
            try {
                uri = new URI(url);
            } catch (URISyntaxException e) {
                return Optional.empty();
            }
            if (uri.getScheme() == null || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return Optional.empty();
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            int port = uri.getPort() >= 0 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
            return Optional.of(new Address(scheme, uri.getHost().toLowerCase(Locale.ROOT), port,
                    uri.getRawPath().replaceAll("/+$", "")));
        }
    }

    public Optional<Required> firstMissing(Map<String, ?> providerSettings) {
        return required.stream().filter(setting -> !setting.satisfiedBy(providerSettings)).findFirst();
    }
}
