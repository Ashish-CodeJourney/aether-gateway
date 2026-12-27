package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.observability.MicrometerMetricsAdapter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Issues #198, #199: the provider problem gauges follow the provider status, including a problem that clears later. */
class ProviderProblemMetricsPollerTest {

    private static ProviderProblem missing(String provider) {
        return new ProviderProblem(provider, ProviderProblem.Kind.CREDENTIALS_MISSING, "environment variable X (apiKeyEnvVar) is not set");
    }

    @Test
    void aProviderIsReportedWhileItsCredentialsAreMissingAndClearedOnceTheyAppear() {
        var registry = new SimpleMeterRegistry();
        var problems = new AtomicReference<>(List.of(missing("openai"), missing("claude")));
        var poller = new ProviderProblemMetricsPoller(problems::get, new MicrometerMetricsAdapter(registry));

        poller.pollProviderProblems();

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "claude").gauge().value()).isEqualTo(1.0);

        problems.set(List.of(missing("claude")));
        poller.pollProviderProblems();

        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "openai").gauge().value()).isEqualTo(0.0);
        assertThat(registry.get("aether_gateway_provider_credentials_missing").tags("provider", "claude").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void nothingIsReportedWhenEveryProviderHasCredentials() {
        var registry = new SimpleMeterRegistry();

        new ProviderProblemMetricsPoller(List::of, new MicrometerMetricsAdapter(registry)).pollProviderProblems();

        assertThat(registry.find("aether_gateway_provider_credentials_missing").gauges()).isEmpty();
    }

    @Test
    void aProviderIsReportedWhileItsAddressIsUnverifiedOrRefusedAndClearedOnceItPasses() {
        var registry = new SimpleMeterRegistry();
        var problems = new AtomicReference<>(List.of(
                new ProviderProblem("late", ProviderProblem.Kind.ADDRESS_UNVERIFIED, "host could not be resolved"),
                new ProviderProblem("rebound", ProviderProblem.Kind.ADDRESS_REFUSED, "resolves to a private address")));
        var poller = new ProviderProblemMetricsPoller(problems::get, new MicrometerMetricsAdapter(registry));

        poller.pollProviderProblems();

        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "late").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "rebound").gauge().value()).isEqualTo(1.0);
        assertThat(registry.find("aether_gateway_provider_credentials_missing").gauges()).isEmpty();

        problems.set(List.of());
        poller.pollProviderProblems();

        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "late").gauge().value()).isEqualTo(0.0);
        assertThat(registry.get("aether_gateway_provider_address_unverified").tags("provider", "rebound").gauge().value()).isEqualTo(0.0);
    }
}
