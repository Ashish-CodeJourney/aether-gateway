package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.observability.MicrometerMetricsAdapter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #198: the missing-credentials gauge follows the provider status, including a credential that appears later. */
class ProviderCredentialMetricsPollerTest {

    private static ProviderProblem missing(String provider) {
        return new ProviderProblem(provider, ProviderProblem.Kind.CREDENTIALS_MISSING, "environment variable X (apiKeyEnvVar) is not set");
    }

    @Test
    void aProviderIsReportedWhileItsCredentialsAreMissingAndClearedOnceTheyAppear() {
        var registry = new SimpleMeterRegistry();
        var problems = new AtomicReference<>(List.of(missing("openai"), missing("claude")));
        var poller = new ProviderCredentialMetricsPoller(problems::get, new MicrometerMetricsAdapter(registry));

        poller.pollProviderCredentials();

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "claude").gauge().value()).isEqualTo(1.0);

        problems.set(List.of(missing("claude")));
        poller.pollProviderCredentials();

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(0.0);
        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "claude").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void nothingIsReportedWhenEveryProviderHasCredentials() {
        var registry = new SimpleMeterRegistry();

        new ProviderCredentialMetricsPoller(List::of, new MicrometerMetricsAdapter(registry)).pollProviderCredentials();

        assertThat(registry.find("aether_gateway_provider_credentials_missing").gauges()).isEmpty();
    }
}
