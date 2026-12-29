package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class StreamAttributionErrorTest {

    @Test
    @SuppressWarnings("deprecation")
    void theErrorOfAStreamCarriesEverythingTheFailureAndTheRouteKnow() {
        EndedBy endedBy = new EndedBy("fallback", "m");
        StreamAttribution route = new StreamAttribution(null, 2, List.of("primary", "fallback"), 3, Optional.of(endedBy));
        ProviderStreamException failure = new ProviderStreamException(401, "provider_auth_failed", "refused", false,
                Optional.empty(), Optional.of(Usage.of(5, 1)), Optional.of("invalid_api_key"));

        assertThat(route.errorOf(failure)).isEqualTo(new ProviderResponse.ProviderError("provider_auth_failed", "refused", 401, false,
                2, List.of("primary", "fallback"), 3, Optional.empty(), Optional.of(Usage.of(5, 1)), Optional.of("invalid_api_key"),
                Optional.of(endedBy)));
    }

    @Test
    void theWaitAProviderAskedForIsCarried() {
        ProviderStreamException failure = new ProviderStreamException(429, "rate_limited", "slow down", true,
                Optional.of(Duration.ofSeconds(3)));

        assertThat(new StreamAttribution(null, 1, List.of("primary"), 1).errorOf(failure).retryAfter()).contains(Duration.ofSeconds(3));
    }
}
