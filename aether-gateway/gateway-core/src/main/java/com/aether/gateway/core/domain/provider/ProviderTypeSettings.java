package com.aether.gateway.core.domain.provider;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Issue #196: what one built-in provider type needs in routing.yaml -
 * how it gets the address it calls, and the settings a provider of that
 * type cannot be loaded without. Loading validates against these rows
 * and the providers guide prints them, so the two cannot drift.
 *
 * <p>{@code baseUrlPattern} is the default URL itself for
 * {@link BaseUrl#DEFAULT}, the shape of the derived URL for
 * {@link BaseUrl#DERIVED}, and null otherwise.
 */
public record ProviderTypeSettings(String type, BaseUrl baseUrl, String baseUrlPattern, List<Required> required) {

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

    public Optional<String> defaultBaseUrl() {
        return baseUrl == BaseUrl.DEFAULT ? Optional.of(baseUrlPattern) : Optional.empty();
    }

    public Optional<Required> firstMissing(Map<String, ?> providerSettings) {
        return required.stream().filter(setting -> !setting.satisfiedBy(providerSettings)).findFirst();
    }
}
