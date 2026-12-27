package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #193: what the gateway does with its timeout settings when it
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
