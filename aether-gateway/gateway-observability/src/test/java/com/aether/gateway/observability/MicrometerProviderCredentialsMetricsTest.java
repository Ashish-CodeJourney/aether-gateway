package com.aether.gateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #198: a provider the gateway has no credentials for is visible as a gauge, and clears when the credentials appear. */
class MicrometerProviderCredentialsMetricsTest {

    @Test
    void theGaugeIsOneWhileAProvidersCredentialsAreMissingAndZeroOnceTheyAreNot() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordProviderCredentialsMissing("openai", true);
        metrics.recordProviderCredentialsMissing("claude", false);

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "claude").gauge().value()).isEqualTo(0.0);

        metrics.recordProviderCredentialsMissing("openai", false);

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(0.0);
        assertThat(registry.find("aether_gateway_provider_credentials_missing").gauges()).hasSize(2);
    }

    @Test
    void theAddressGaugeIsOneWhileAProvidersHostIsUnverifiedOrRefusedAndZeroOnceItPasses() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordProviderAddressUnverified("openai", true);

        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "openai").gauge().value()).isEqualTo(1.0);

        metrics.recordProviderAddressUnverified("openai", false);

        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "openai").gauge().value()).isEqualTo(0.0);
    }

    @Test
    void theCounterRisesEachTimeAProviderRefusesTheGatewaysCredentials() {
        var registry = new SimpleMeterRegistry();
        var metrics = new MicrometerMetricsAdapter(registry);

        metrics.recordProviderAuthFailed("openai");
        metrics.recordProviderAuthFailed("openai");

        assertThat(registry.get("aether_gateway_provider_auth_failures_total").tag("provider", "openai").counter().count()).isEqualTo(2.0);
    }
}
