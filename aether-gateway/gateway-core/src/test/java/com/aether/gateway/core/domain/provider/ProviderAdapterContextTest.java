package com.aether.gateway.core.domain.provider;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderAdapterContextTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private static ProviderAdapterContext context(Map<String, String> environment) {
        return new ProviderAdapterContext(environment, Path.of("/home/test"), FIXED, (description, url) -> { });
    }

    @Test
    void readsAnEnvironmentVariableFromTheEnvironmentItWasGiven() {
        assertThat(context(Map.of("MY_KEY", "secret")).environmentVariable("MY_KEY")).contains("secret");
    }

    @Test
    void anUnsetBlankOrUnnamedEnvironmentVariableIsAbsent() {
        ProviderAdapterContext context = context(Map.of("BLANK", "  ", "EMPTY", ""));

        assertThat(context.environmentVariable("UNSET")).isEmpty();
        assertThat(context.environmentVariable("BLANK")).isEmpty();
        assertThat(context.environmentVariable("EMPTY")).isEmpty();
        assertThat(context.environmentVariable(null)).isEmpty();
    }

    @Test
    void carriesNoApiKeyUntilOneIsResolvedForAProvider() {
        ProviderAdapterContext shared = context(Map.of());

        ProviderAdapterContext forOneProvider = shared.withApiKey("sk-one");

        assertThat(shared.apiKey()).isNull();
        assertThat(forOneProvider.apiKey()).isEqualTo("sk-one");
        assertThat(forOneProvider.environment()).isEqualTo(shared.environment());
        assertThat(forOneProvider.userHome()).isEqualTo(shared.userHome());
        assertThat(forOneProvider.clock()).isSameAs(FIXED);
    }

    @Test
    void aTestSwapsTheEnvironmentAndHomeDirectoryWithoutTouchingTheRest() {
        List<String> validated = new ArrayList<>();
        ProviderAdapterContext real = new ProviderAdapterContext(Map.of("REAL", "1"), Path.of("/home/real"), FIXED,
                (description, url) -> validated.add(description + " " + url));

        ProviderAdapterContext hermetic = real.withEnvironment(Map.of("FAKE", "2")).withUserHome(Path.of("/tmp/fake-home"));
        hermetic.endpoints().validate("token endpoint", "https://example.com");

        assertThat(hermetic.environment()).containsOnlyKeys("FAKE");
        assertThat(hermetic.userHome()).isEqualTo(Path.of("/tmp/fake-home"));
        assertThat(hermetic.clock()).isSameAs(FIXED);
        assertThat(validated).containsExactly("token endpoint https://example.com");
        assertThat(real.environment()).containsOnlyKeys("REAL");
    }

    @Test
    void theSystemContextReadsTheRealEnvironmentAndHomeDirectory() {
        ProviderAdapterContext system = ProviderAdapterContext.ofSystem((description, url) -> { });

        assertThat(system.environment()).isEqualTo(System.getenv());
        assertThat(system.userHome()).isEqualTo(Path.of(System.getProperty("user.home")));
        assertThat(system.clock()).isEqualTo(Clock.systemUTC());
        assertThat(system.apiKey()).isNull();
    }

    @Test
    void neverPrintsTheEnvironmentOrTheApiKey() {
        ProviderAdapterContext context = context(Map.of("MY_KEY", "env-secret")).withApiKey("sk-secret");

        assertThat(context.toString()).doesNotContain("env-secret").doesNotContain("sk-secret").doesNotContain("MY_KEY");
    }

    @Test
    void carriesTheDefaultUpstreamTimeoutsUntilTheWiringSetsOthers() {
        ProviderAdapterContext shared = context(Map.of());
        UpstreamTimeouts quick = UpstreamTimeouts.DEFAULTS.with(
                TimeoutOverrides.of(Map.of(UpstreamLimit.CONNECT, Duration.ofSeconds(1))));

        ProviderAdapterContext forOneProvider = shared.withTimeouts(quick);

        assertThat(shared.timeouts()).isEqualTo(UpstreamTimeouts.DEFAULTS);
        assertThat(forOneProvider.timeouts()).isEqualTo(quick);
        assertThat(forOneProvider.environment()).isEqualTo(shared.environment());
        assertThat(forOneProvider.clock()).isSameAs(FIXED);
    }

    @Test
    void theTimeoutsSurviveResolvingAnApiKeyAndSwappingTheEnvironment() {
        UpstreamTimeouts quick = UpstreamTimeouts.DEFAULTS.with(
                TimeoutOverrides.of(Map.of(UpstreamLimit.RESPONSE, Duration.ofSeconds(3))));

        ProviderAdapterContext context = context(Map.of()).withTimeouts(quick)
                .withApiKey("sk-one").withEnvironment(Map.of("A", "1")).withUserHome(Path.of("/tmp/other"));

        assertThat(context.timeouts()).isEqualTo(quick);
        assertThat(context.apiKey()).isEqualTo("sk-one");
    }

    @Test
    void theConstructorThatPredatesTimeoutsStillBuildsAContextWithTheDefaults() {
        ProviderAdapterContext context = new ProviderAdapterContext(Map.of(), Path.of("/home/test"), FIXED, (description, url) -> { }, "sk-one");

        assertThat(context.timeouts()).isEqualTo(UpstreamTimeouts.DEFAULTS);
        assertThat(context.apiKey()).isEqualTo("sk-one");
    }
}
