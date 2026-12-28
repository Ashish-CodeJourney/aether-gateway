package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the gateway does with its timeout settings when it
 * starts. Left alone they are the documented defaults; a value that
 * cannot be a limit, in a property or in routing.yaml, stops the gateway
 * from starting and says which setting is wrong.
 */
class UpstreamTimeoutsStartupTest {

    private static final String ONE_ECHO_PROVIDER = """
            providers:
              echo:
                type: echo
            %s
            routes: []
            """;

    @Configuration(proxyBeanMethods = false)
    static class RecordsTheLimits {
        static final AtomicReference<UpstreamTimeouts> SEEN = new AtomicReference<>();

        @Bean
        ProviderAdapterFactory recordingTheLimitsItIsHanded() {
            return (provider, context) -> {
                SEEN.set(context.timeouts());
                return Optional.empty();
            };
        }
    }

    private static SpringApplicationBuilder gateway(Class<?>... extra) {
        Class<?>[] sources = new Class<?>[extra.length + 1];
        sources[0] = AetherGatewayApplication.class;
        System.arraycopy(extra, 0, sources, 1, extra.length);
        return new SpringApplicationBuilder(sources).profiles("lite");
    }

    private static String[] arguments(Path tempDir, Path routing, String... more) {
        String[] common = {"--server.port=0", "--aether.routing.config-path=" + routing,
                "--aether.cost-model.config-path=../cost-model.yaml", "--aether.lite.data-dir=" + tempDir.resolve("data")};
        String[] all = new String[common.length + more.length];
        System.arraycopy(common, 0, all, 0, common.length);
        System.arraycopy(more, 0, all, common.length, more.length);
        return all;
    }

    @Test
    void withNothingConfiguredTheGatewayUsesTheDocumentedDefaults(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), ONE_ECHO_PROVIDER.formatted(""));

        try (ConfigurableApplicationContext context = gateway(RecordsTheLimits.class).run(arguments(tempDir, routing))) {
            assertThat(context.isRunning()).isTrue();
            assertThat(RecordsTheLimits.SEEN.get()).isEqualTo(UpstreamTimeouts.DEFAULTS);
        }
    }

    @ParameterizedTest
    @CsvSource({"connect,0s", "response,-5s", "first-chunk,2h", "stream-idle,0ms", "request,PT0S"})
    void aLimitOfZeroBelowZeroOrOverAnHourStopsTheGatewayFromStarting(String limit, String value, @TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), ONE_ECHO_PROVIDER.formatted(""));

        assertThatThrownBy(() -> gateway().run(arguments(tempDir, routing, "--aether.routing.timeouts." + limit + "=" + value)))
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.timeouts")
                .hasMessageContaining("longer than zero and at most 1h");
    }

    @ParameterizedTest
    @CsvSource({"connect,5", "response,30", "first-chunk,30000", "stream-idle,15", "request,600", "batch-transfer,1800"})
    void aLimitWrittenWithoutAUnitStopsTheGatewayFromStartingBecauseItsUnitIsAnyonesGuess(
            String limit, String value, @TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), ONE_ECHO_PROVIDER.formatted(""));

        assertThatThrownBy(() -> gateway().run(arguments(tempDir, routing, "--aether.routing.timeouts." + limit + "=" + value)))
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.timeouts." + limit)
                .hasMessageContaining("'" + value + "'")
                .hasMessageContaining("unit");
    }

    @ParameterizedTest
    @CsvSource({"10,unit", "2h,from 0s to 1h", "soon,unit"})
    void aLongestRetryAfterWaitThatCannotBeOneStopsTheGatewayFromStarting(String value, String reason, @TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), ONE_ECHO_PROVIDER.formatted(""));

        assertThatThrownBy(() -> gateway().run(arguments(tempDir, routing, "--aether.routing.retry-after.max-wait=" + value)))
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aether.routing.retry-after.max-wait")
                .hasMessageContaining(reason);
    }

    @Test
    void thePropertiesSetTheLimitsEveryProviderIsBuiltWith(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), ONE_ECHO_PROVIDER.formatted(""));

        try (ConfigurableApplicationContext context = gateway(RecordsTheLimits.class).run(arguments(tempDir, routing,
                "--aether.routing.timeouts.connect=2s", "--aether.routing.timeouts.response=45s",
                "--aether.routing.timeouts.first-chunk=20s", "--aether.routing.timeouts.stream-idle=PT15S",
                "--aether.routing.timeouts.request=90s", "--aether.routing.timeouts.batch-transfer=45m"))) {
            assertThat(context.isRunning()).isTrue();
            assertThat(RecordsTheLimits.SEEN.get()).isEqualTo(new UpstreamTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(45),
                    Duration.ofSeconds(20), Duration.ofSeconds(15), Duration.ofSeconds(90), Duration.ofMinutes(45)));
        }
    }

    @Test
    void anInvalidTimeoutsBlockInRoutingYamlStopsTheGatewayFromStarting(@TempDir Path tempDir) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"),
                ONE_ECHO_PROVIDER.formatted("    timeouts: { response: soon }"));

        assertThatThrownBy(() -> gateway().run(arguments(tempDir, routing)))
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Provider 'echo'")
                .hasMessageContaining("timeouts.response")
                .hasMessageContaining("soon");
    }
}
