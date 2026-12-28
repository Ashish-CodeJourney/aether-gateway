package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.ResilienceSetting;
import com.aether.gateway.router.routing.ResilienceSettings;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gateway's retries, circuit breakers and bulkheads come from the
 * {@code aether.routing.*} properties it shares with the Spring Boot
 * starter. Left alone they are the documented defaults; a value that
 * cannot be used stops the gateway from starting and is named.
 */
class ResilienceSettingsStartupTest {

    @Configuration(proxyBeanMethods = false)
    static class OneProviderThatIsDown {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Bean
        ProviderAdapterFactory down() {
            return (provider, context) -> Optional.of(new ProviderAdapter() {
                @Override
                public String providerName() {
                    return provider.name();
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    CALLS.incrementAndGet();
                    UpstreamFailure down = UpstreamFailure.httpStatus(503, "down");
                    return (request.model().equals("asks-for-100ms") ? down.withRetryAfter(Optional.of(Duration.ofMillis(100))) : down).asProviderError();
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    throw new UnsupportedOperationException("not streamed here");
                }
            });
        }
    }

    @TempDir
    Path dir;

    private ConfigurableApplicationContext gateway(String... settings) throws IOException {
        Path routing = Files.writeString(dir.resolve("routing.yaml"), """
                providers:
                  only: { type: down }
                routes:
                  - { alias: smart, chain: [ { provider: only, model: m } ] }
                  - { alias: patient, chain: [ { provider: only, model: asks-for-100ms } ] }
                """);
        String[] arguments = Stream.concat(
                Stream.of("--server.port=0", "--aether.routing.config-path=" + routing, "--aether.cost-model.config-path=../cost-model.yaml",
                        "--aether.lite.data-dir=" + dir.resolve("data")),
                Stream.of(settings).map(setting -> "--" + setting)).toArray(String[]::new);
        return new SpringApplicationBuilder(AetherGatewayApplication.class, OneProviderThatIsDown.class).profiles("lite").run(arguments);
    }

    @Test
    void withNothingConfiguredTheGatewayUsesTheSharedDefaults() throws IOException {
        try (ConfigurableApplicationContext context = gateway()) {
            assertThat(context.getBean(ResilienceSettings.class)).isEqualTo(ResilienceSettings.DEFAULTS);
        }
    }

    @Test
    void thePropertiesReachTheRouter() throws IOException {
        try (ConfigurableApplicationContext context = gateway(
                "aether.routing.retries.per-provider=3", "aether.routing.retries.backoff-base=0s",
                "aether.routing.circuit-breaker.window=20", "aether.routing.circuit-breaker.minimum-calls=10",
                "aether.routing.bulkhead.max-concurrent-calls=7")) {
            assertThat(callsFor("smart", context)).isEqualTo(4);
            CircuitBreakerConfig breaker = context.getBean(CircuitBreakerRegistry.class).circuitBreaker("only:m").getCircuitBreakerConfig();
            assertThat(breaker.getSlidingWindowSize()).isEqualTo(20);
            assertThat(breaker.getMinimumNumberOfCalls()).isEqualTo(10);
            assertThat(context.getBean(BulkheadRegistry.class).bulkhead("only").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(7);
            assertThat(context.getBean(RetryBackoff.class).delayMillis(5, new java.util.Random())).isZero();
        }
    }

    /** The provider asks for 100ms, and one failure opens its circuit. */
    @ParameterizedTest
    @CsvSource({"1, 20ms, 2", "1, 5s, 1", "1, 1h, 1", "0, 20ms, 1"})
    void aProvidersWaitIsMadeOnlyWithinTheConfiguredRetriesAndIfTheCircuitIsOpenForLess(int retries, String openTime, int calls) throws IOException {
        try (ConfigurableApplicationContext context = gateway("aether.routing.retries.per-provider=" + retries,
                "aether.routing.circuit-breaker.window=1", "aether.routing.circuit-breaker.minimum-calls=1",
                "aether.routing.circuit-breaker.open-time=" + openTime)) {
            assertThat(callsFor("patient", context)).isEqualTo(calls);
        }
    }

    private static int callsFor(String route, ConfigurableApplicationContext context) {
        OneProviderThatIsDown.CALLS.set(0);
        context.getBean("resilientRouter", ResilientRouter.class)
                .complete(new ChatCompletionRequest(route, List.of(new ChatMessage("user", "hi")), false));
        return OneProviderThatIsDown.CALLS.get();
    }

    @ParameterizedTest
    @EnumSource(ResilienceSetting.class)
    void aBadValueStopsTheGatewayFromStartingAndNamesTheProperty(ResilienceSetting setting) {
        assertThatThrownBy(() -> gateway(setting.property() + "=plenty").close())
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(setting.property())
                .hasMessageContaining("'plenty'");
    }
}
