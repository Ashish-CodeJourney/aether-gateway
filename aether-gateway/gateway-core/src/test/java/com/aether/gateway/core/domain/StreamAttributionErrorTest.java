package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

class StreamAttributionErrorTest {

    private static final EndedBy ENDED_BY = new EndedBy("fallback", "m");
    private static final StreamAttribution ROUTE = new StreamAttribution(null, 2, List.of("primary", "fallback"), 3, Optional.of(ENDED_BY));

    @Test
    void theErrorOfAStreamCarriesEveryComponentOfARefusedKey() {
        ProviderStreamException failure = new ProviderStreamException(401, "provider_auth_failed", "refused", true,
                Optional.empty(), Optional.of(Usage.of(5, 1)), Optional.of("invalid_api_key"));

        assertThat(componentsOf(ROUTE.errorOf(failure))).isEqualTo(expected("provider_auth_failed", "refused", 401,
                Optional.empty(), Optional.of("invalid_api_key")));
    }

    @Test
    void theErrorOfAStreamCarriesTheWaitAProviderAskedFor() {
        ProviderStreamException failure = new ProviderStreamException(429, "rate_limited", "slow down", true,
                Optional.of(Duration.ofSeconds(3)), Optional.of(Usage.of(5, 1)), Optional.empty());

        assertThat(componentsOf(ROUTE.errorOf(failure))).isEqualTo(expected("rate_limited", "slow down", 429,
                Optional.of(Duration.ofSeconds(3)), Optional.empty()));
    }

    /** Keyed by component name, so that a component added to the record fails these tests until it is carried. */
    private static Map<String, Object> expected(String errorCode, String message, int httpStatus, Optional<Duration> retryAfter,
                                                Optional<String> providerCode) {
        return Map.ofEntries(
                entry("errorCode", errorCode),
                entry("message", message),
                entry("httpStatus", httpStatus),
                entry("retryable", true),
                entry("attemptCount", 2),
                entry("failoverChain", List.of("primary", "fallback")),
                entry("upstreamAttempts", 3),
                entry("retryAfter", retryAfter),
                entry("usage", Optional.of(Usage.of(5, 1))),
                entry("providerCode", providerCode),
                entry("endedBy", Optional.of(ENDED_BY)));
    }

    private static Map<String, Object> componentsOf(ProviderResponse.ProviderError error) {
        return Stream.of(ProviderResponse.ProviderError.class.getRecordComponents())
                .collect(Collectors.toMap(RecordComponent::getName, component -> read(component, error)));
    }

    private static Object read(RecordComponent component, ProviderResponse.ProviderError error) {
        try {
            return component.getAccessor().invoke(error);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
