package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The starter bounds every upstream call. The limits come
 * from {@code aether.routing.timeouts.*} and from the {@code timeouts:}
 * blocks of routing.yaml, reach every provider adapter factory through
 * its context, and are enforced by the router whatever the adapter does.
 */
class UpstreamTimeoutsTest {

    private static final Duration WELL_WITHIN_A_TEST = Duration.ofSeconds(10);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class));

    @TempDir
    Path tempDir;

    /** Accepts connections and never answers them. */
    private static final class SilentProvider implements AutoCloseable {
        private final ServerSocket server;
        private final List<Socket> held = new CopyOnWriteArrayList<>();

        SilentProvider() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        held.add(server.accept());
                    }
                } catch (IOException closed) {
                    // the test is over
                }
            });
        }

        String baseUrl() {
            return "http://localhost:" + server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (Socket socket : held) {
                socket.close();
            }
        }
    }

    /** A provider type whose adapter never returns until it is interrupted, and which records the limits it was built with. */
    private static final class HangingType implements ProviderAdapterFactory {
        private final Map<String, UpstreamTimeouts> builtWith = new ConcurrentHashMap<>();
        private final CountDownLatch cancelled = new CountDownLatch(1);

        @Override
        public Optional<ProviderAdapter> create(com.aether.gateway.core.domain.provider.ProviderDefinition provider,
                                                ProviderAdapterContext context) {
            if (!"hang-test".equals(provider.type())) {
                return Optional.empty();
            }
            builtWith.put(provider.name(), context.timeouts());
            return Optional.of(new ProviderAdapter() {
                @Override
                public String providerName() {
                    return provider.name();
                }

                @Override
                public ProviderResponse invoke(ChatCompletionRequest request) {
                    return hang();
                }

                @Override
                public EmbeddingOutcome embed(EmbeddingRequest request) {
                    return hang();
                }

                @Override
                public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                    return JdkFlowAdapter.publisherToFlowPublisher(
                            Flux.<ProviderResponse.StreamChunk>never().doOnCancel(cancelled::countDown));
                }
            });
        }

        private <T> T hang() {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException interrupted) {
                cancelled.countDown();
            }
            throw new IllegalStateException("cancelled before any answer");
        }
    }

    private static final String HANGING_THEN_ECHO = """
            providers:
              hanging:
                type: hang-test
              tuned:
                type: hang-test
                timeouts: { connect: 1s, response: 40s }
              echo:
                type: echo
            routes:
              - alias: fails-over
                chain:
                  - { provider: hanging, model: m1 }
                  - { provider: echo, model: echo-1 }
                timeouts: { response: 300ms, firstChunk: 300ms }
              - alias: nobody-else
                chain:
                  - { provider: hanging, model: m1 }
                timeouts: { request: 300ms }
              - alias: patient
                chain:
                  - { provider: tuned, model: m1 }
                timeouts: { response: 10m }
            """;

    private Path routing(String yaml) throws IOException {
        return Files.writeString(tempDir.resolve("routing.yaml"), yaml);
    }

    private static ChatCompletionRequest chat(String model, boolean stream) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hello")), stream);
    }

    @Test
    void withNothingConfiguredEveryFactoryIsHandedTheDefaultLimits() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO))
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(type.builtWith.get("hanging")).isEqualTo(UpstreamTimeouts.DEFAULTS);
                });
    }

    @Test
    void thePropertiesSetTheLimitsEveryFactoryIsHanded() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO),
                        "aether.routing.timeouts.connect=2s",
                        "aether.routing.timeouts.response=45s",
                        "aether.routing.timeouts.first-chunk=20s",
                        "aether.routing.timeouts.stream-idle=PT15S",
                        "aether.routing.timeouts.request=90s",
                        "aether.routing.timeouts.batch-transfer=45m")
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> assertThat(type.builtWith.get("hanging")).isEqualTo(new UpstreamTimeouts(
                        Duration.ofSeconds(2), Duration.ofSeconds(45), Duration.ofSeconds(20), Duration.ofSeconds(15), Duration.ofSeconds(90),
                        Duration.ofMinutes(45))));
    }

    @ParameterizedTest
    @CsvSource({"connect,5", "response,30", "first-chunk,30000", "stream-idle,15", "request,600", "batch-transfer,1800"})
    void aLimitWrittenWithoutAUnitStopsTheApplicationFromStartingBecauseItsUnitIsAnyonesGuess(String limit, String value) {
        runner.withPropertyValues("aether.routing.timeouts." + limit + "=" + value)
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("aether.routing.timeouts." + limit)
                        .hasMessageContaining("'" + value + "'")
                        .hasMessageContaining("unit"));
    }

    @Test
    void aProvidersOwnTimeoutsWinOverThePropertiesAndItsConnectionAllowsWhatItsLongestRouteAsksFor() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO),
                        "aether.routing.timeouts.connect=2s",
                        "aether.routing.timeouts.stream-idle=15s")
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> {
                    UpstreamTimeouts tuned = type.builtWith.get("tuned");
                    assertThat(tuned.connect()).isEqualTo(Duration.ofSeconds(1));
                    assertThat(tuned.response()).isEqualTo(Duration.ofMinutes(10));
                    assertThat(tuned.streamIdle()).isEqualTo(Duration.ofSeconds(15));
                    assertThat(tuned.firstChunk()).isEqualTo(UpstreamTimeouts.DEFAULTS.firstChunk());
                });
    }

    @Test
    void thePropertiesAlsoSetTheLimitsWhenTheApplicationSuppliesItsOwnAdapterContext() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO),
                        "aether.routing.timeouts.response=45s")
                .withBean(ProviderAdapterFactory.class, () -> type)
                .withBean(ProviderAdapterContext.class, () -> ProviderAdapterResolver.systemContext().withEnvironment(Map.of()))
                .run(context -> assertThat(type.builtWith.get("hanging").response()).isEqualTo(Duration.ofSeconds(45)));
    }

    @Test
    void anAdapterThatNeverReturnsIsCutAtItsRoutesLimitAndTheChatRequestFailsOver() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO))
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> {
                    ProviderResponse chat = context.getBean(ChatCompletionUseCase.class).complete(chat("fails-over", false));

                    assertThat(chat).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                        assertThat(completion.servedByProvider()).isEqualTo("echo");
                        assertThat(completion.failoverChain()).containsExactly("hanging", "echo");
                    });
                    assertThat(type.cancelled.await(WELL_WITHIN_A_TEST.toSeconds(), TimeUnit.SECONDS)).isTrue();
                });
    }

    @Test
    void aStreamThatNeverStartsIsCutAtItsRoutesLimitAndTheRequestFailsOver() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO))
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> {
                    List<ProviderResponse.StreamChunk> streamed = JdkFlowAdapter
                            .flowPublisherToFlux(context.getBean(ChatStreamUseCase.class).stream(chat("fails-over", true)))
                            .collectList().block(WELL_WITHIN_A_TEST);

                    assertThat(streamed).isNotEmpty();
                    assertThat(type.cancelled.await(WELL_WITHIN_A_TEST.toSeconds(), TimeUnit.SECONDS)).isTrue();
                });
    }

    @Test
    void anEmbeddingsCallThatNeverReturnsIsCutAtItsRoutesLimit() throws IOException {
        HangingType type = new HangingType();

        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO))
                .withBean(ProviderAdapterFactory.class, () -> type)
                .run(context -> {
                    EmbeddingOutcome embedded = context.getBean(EmbeddingUseCase.class)
                            .embed(new EmbeddingRequest("fails-over", List.of("hello"), null));

                    // echo has no embeddings, so nobody is left once the hanging provider is cut
                    assertThat(embedded).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class, failure -> {
                        assertThat(failure.error().errorCode()).isEqualTo("provider_timeout");
                        assertThat(failure.error().failoverChain()).containsExactly("hanging", "echo");
                    });
                    assertThat(type.cancelled.await(WELL_WITHIN_A_TEST.toSeconds(), TimeUnit.SECONDS)).isTrue();
                });
    }

    @Test
    void aRequestNoProviderAnswersInTimeEndsAs504ProviderTimeoutNamingTheLimit() throws IOException {
        runner.withPropertyValues("aether.routing.location=file:" + routing(HANGING_THEN_ECHO))
                .withBean(ProviderAdapterFactory.class, HangingType::new)
                .run(context -> assertThat(context.getBean(ChatCompletionUseCase.class).complete(chat("nobody-else", false)))
                        .isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
                            assertThat(error.httpStatus()).isEqualTo(504);
                            assertThat(error.errorCode()).isEqualTo("provider_timeout");
                            assertThat(error.message()).contains("hanging").contains("timeouts.request");
                        }));
    }

    @Test
    void aBuiltInProviderThatAcceptsTheCallAndNeverAnswersIsCutAtTheConfiguredLimitAndTheRequestFailsOver() throws IOException {
        try (SilentProvider silent = new SilentProvider()) {
            Path routing = routing("""
                    providers:
                      silent:
                        type: openai-compatible
                        baseUrl: %s/v1
                      echo:
                        type: echo
                    routes:
                      - alias: smart
                        chain:
                          - { provider: silent, model: m1 }
                          - { provider: echo, model: echo-1 }
                    """.formatted(silent.baseUrl()));

            runner.withPropertyValues("aether.routing.location=file:" + routing,
                            "aether.security.allowed-provider-hosts=localhost",
                            "aether.routing.timeouts.response=300ms",
                            "aether.routing.timeouts.first-chunk=300ms")
                    .run(context -> {
                        long started = System.nanoTime();
                        ProviderResponse chat = context.getBean(ChatCompletionUseCase.class).complete(chat("smart", false));
                        List<ProviderResponse.StreamChunk> streamed = JdkFlowAdapter
                                .flowPublisherToFlux(context.getBean(ChatStreamUseCase.class).stream(chat("smart", true)))
                                .collectList().block(WELL_WITHIN_A_TEST);

                        assertThat(chat).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                                completion -> assertThat(completion.servedByProvider()).isEqualTo("echo"));
                        assertThat(streamed).isNotEmpty();
                        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(WELL_WITHIN_A_TEST);
                    });
        }
    }

    @ParameterizedTest
    @CsvSource({"connect,0s", "response,-5s", "first-chunk,2h", "stream-idle,0ms", "request,PT0S"})
    void aLimitOfZeroBelowZeroOrOverAnHourStopsTheApplicationFromStarting(String limit, String value) {
        runner.withPropertyValues("aether.routing.timeouts." + limit + "=" + value)
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("aether.routing.timeouts")
                        .hasMessageContaining("longer than zero and at most 1h"));
    }

    @Test
    void anInvalidTimeoutsBlockInRoutingYamlStopsTheApplicationFromStarting() throws IOException {
        Path routing = routing("""
                providers:
                  echo:
                    type: echo
                    timeouts: { response: soon }
                routes: []
                """);

        runner.withPropertyValues("aether.routing.location=file:" + routing)
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Provider 'echo'")
                        .hasMessageContaining("timeouts.response")
                        .hasMessageContaining("soon"));
    }
}
