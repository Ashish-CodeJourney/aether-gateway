package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.routing.GlobalTimeouts;
import com.aether.gateway.router.routing.ResilienceSetting;
import com.aether.gateway.router.routing.ResilienceSettings;
import com.aether.gateway.testkit.Circuits;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application on the starter sets retries, circuit breakers and
 * bulkheads with the gateway's own properties, and the two cannot drift
 * apart: not in the names, not in the defaults and not in what is refused.
 */
class ResilienceSettingsTest {

    /** Fails every call and counts them. */
    private static final class DownProvider implements ProviderAdapterFactory {
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public Optional<ProviderAdapter> create(com.aether.gateway.core.domain.provider.ProviderDefinition provider,
                                                com.aether.gateway.core.domain.provider.ProviderAdapterContext context) {
            return Optional.of(new ProviderAdapter() {
                @Override
                public String providerName() {
                    return provider.name();
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    calls.incrementAndGet();
                    return new ProviderResponse.ProviderError("provider_error", "down", 503, true);
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    throw new UnsupportedOperationException("not streamed here");
                }
            });
        }
    }

    private final DownProvider provider = new DownProvider();

    @TempDir
    Path dir;

    private ApplicationContextRunner starter(String... properties) throws IOException {
        Path routing = Files.writeString(dir.resolve("routing.yaml"), """
                providers:
                  only: { type: down }
                routes:
                  - { alias: smart, chain: [ { provider: only, model: m } ] }
                """);
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withBean(ProviderAdapterFactory.class, () -> provider)
                .withPropertyValues("aether.routing.location=file:" + routing, "aether.routing.retries.backoff-base=0s")
                .withPropertyValues(properties);
    }

    private static ProviderResponse ask(ChatCompletionUseCase chat) {
        return chat.complete(new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), false));
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,2", "2,3"})
    void aProviderIsRetriedAsOftenAsConfigured(String retries, int calls) throws IOException {
        starter("aether.routing.retries.per-provider=" + retries).run(context -> {
            ask(context.getBean(ChatCompletionUseCase.class));

            assertThat(provider.calls).hasValue(calls);
        });
    }

    @Test
    void theBreakerOpensAfterTheConfiguredNumberOfCallsAndStaysOpenAsLongAsConfigured() throws IOException {
        starter("aether.routing.retries.per-provider=0", "aether.routing.circuit-breaker.window=6",
                "aether.routing.circuit-breaker.minimum-calls=6", "aether.routing.circuit-breaker.open-time=30m",
                "aether.routing.circuit-breaker.failure-rate=100", "aether.routing.circuit-breaker.half-open-calls=1").run(context -> {
            ChatCompletionUseCase chat = context.getBean(ChatCompletionUseCase.class);
            for (int i = 0; i < 9; i++) {
                ask(chat);
            }

            assertThat(provider.calls).hasValue(6);
            CircuitBreaker breaker = context.getBean(CircuitBreakerRegistry.class).circuitBreaker("only:m");
            assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
            CircuitBreakerConfig config = breaker.getCircuitBreakerConfig();
            assertThat(config.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(Duration.ofMinutes(30).toMillis());
            assertThat(config.getFailureRateThreshold()).isEqualTo(100f);
            assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(1);
        });
    }

    /** What the guide tells a test to do between two scenarios. */
    @Test
    void aTestCanCloseEveryBreakerThroughTheRegistryBean() throws IOException {
        starter().run(context -> {
            ChatCompletionUseCase chat = context.getBean(ChatCompletionUseCase.class);
            for (int i = 0; i < 5; i++) {
                ask(chat);
            }
            int callsUntilItOpened = provider.calls.get();

            Circuits.closeAll(context.getBean("aetherCircuitBreakerRegistry"));
            ask(chat);

            assertThat(callsUntilItOpened).isEqualTo(3);
            assertThat(provider.calls).hasValue(5);
        });
    }

    @Test
    void theBulkheadHasTheConfiguredSize() throws IOException {
        starter("aether.routing.bulkhead.max-concurrent-calls=7").run(context -> assertThat(
                context.getBean(BulkheadRegistry.class).bulkhead("only").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(7));
    }

    @ParameterizedTest
    @EnumSource(ResilienceSetting.class)
    void aBadValueStopsTheApplicationAndNamesTheProperty(ResilienceSetting setting) throws IOException {
        starter(setting.property() + "=plenty").run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(setting.property())
                .hasMessageContaining("'plenty'"));
    }

    @Test
    void withNothingSetTheStarterHasTheSharedDefaults() {
        AetherProperties.Routing routing = new AetherProperties.Routing("classpath:routing.yaml");

        assertThat(routing.resilience()).isEqualTo(ResilienceSettings.DEFAULTS);
        assertThat(routing.timeouts().limits()).isEqualTo(UpstreamTimeouts.DEFAULTS);
    }

    @Test
    void theStarterBindsExactlyTheSharedProperties() {
        Set<String> shared = Stream.concat(
                        Arrays.stream(ResilienceSetting.values()).map(ResilienceSetting::property),
                        Arrays.stream(UpstreamLimit.values()).map(GlobalTimeouts::propertyOf))
                .collect(Collectors.toSet());

        assertThat(Stream.of("timeouts", "retries", "circuitBreaker", "bulkhead", "retryAfter").flatMap(ResilienceSettingsTest::boundUnder))
                .containsExactlyInAnyOrderElementsOf(shared);
    }

    /** The gateway writes its defaults out in application.yml, next to the environment variable for each; they have to be the shared ones. */
    @Test
    void theGatewaysApplicationYmlHasTheSameNamesAndDefaults() throws IOException {
        PropertySource<?> gateway = new YamlPropertySourceLoader()
                .load("gateway", new FileSystemResource("../gateway-proxy/src/main/resources/application.yml")).getFirst();

        assertThat(ResilienceSettings.of(setting -> defaultIn(gateway, setting.property()))).isEqualTo(ResilienceSettings.DEFAULTS);
        assertThat(GlobalTimeouts.of(
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.CONNECT)),
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.RESPONSE)),
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.FIRST_CHUNK)),
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.STREAM_IDLE)),
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.REQUEST)),
                defaultIn(gateway, GlobalTimeouts.propertyOf(UpstreamLimit.BATCH_TRANSFER)))).isEqualTo(UpstreamTimeouts.DEFAULTS);
    }

    private static String defaultIn(PropertySource<?> gateway, String property) {
        String variable = property.toUpperCase(java.util.Locale.ROOT).replace('.', '_').replace('-', '_');
        assertThat(gateway.getProperty(property)).as(property + " in the gateway's application.yml").asString()
                .startsWith("${" + variable + ":").endsWith("}");
        String written = gateway.getProperty(property).toString();
        return written.substring(variable.length() + 3, written.length() - 1);
    }

    @Test
    void everySharedPropertyIsInTheStarterGuideAndTheConfigurationReference() throws IOException {
        String reference = Files.readString(Path.of("../../docs/configuration.md"));
        String guide = Files.readString(Path.of("../../docs/spring-boot-starter.md"));

        assertThat(ResilienceSetting.values()).allSatisfy(setting -> {
            assertThat(reference).contains("`" + setting.property() + "`");
            assertThat(guide).contains(setting.property().substring(setting.property().lastIndexOf('.') + 1) + ":");
        });
    }

    @Test
    void theGuidesExampleForAnswersThatTakeMinutesStartsAndSaysWhatTheGuideSaysItDoes() throws IOException {
        String guide = Files.readString(Path.of("../../docs/spring-boot-starter.md"));
        String section = guide.substring(guide.indexOf("### Resilience and timeouts"));
        String example = section.substring(section.indexOf("```yaml") + 7, section.indexOf("```", section.indexOf("```yaml") + 7));
        PropertySource<?> settings = new YamlPropertySourceLoader()
                .load("example", new org.springframework.core.io.ByteArrayResource(example.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .getFirst();

        starter().withInitializer(context -> context.getEnvironment().getPropertySources().addLast(settings)).run(context -> {
            AetherProperties.Routing routing = context.getBean(AetherProperties.class).routing();
            assertThat(routing.timeouts().limits().response()).isEqualTo(Duration.ofMinutes(20));
            assertThat(routing.timeouts().limits().request()).isEqualTo(Duration.ofMinutes(45));
            assertThat(routing.resilience().retriesPerProvider()).isZero();
            assertThat(routing.resilience().breakerOpenTime()).isEqualTo(Duration.ofMinutes(1));
            assertThat(routing.resilience().maxConcurrentCalls()).isEqualTo(200);
        });
    }

    private static Stream<String> boundUnder(String group) {
        RecordComponent component = Arrays.stream(AetherProperties.Routing.class.getRecordComponents())
                .filter(candidate -> candidate.getName().equals(group)).findFirst().orElseThrow();
        return Arrays.stream(component.getType().getRecordComponents())
                .map(setting -> "aether.routing." + hyphenated(group) + "." + hyphenated(setting.getName()));
    }

    private static String hyphenated(String name) {
        return name.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(java.util.Locale.ROOT);
    }
}
