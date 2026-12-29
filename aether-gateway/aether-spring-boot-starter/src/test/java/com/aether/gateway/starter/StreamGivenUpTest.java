package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** A caller that gives up on a stream before its first chunk is told how far the router had come: two tries on one provider, one on the next. */
class StreamGivenUpTest {

    private static final Duration LONG_ENOUGH_TO_REACH_THE_FALLBACK = Duration.ofSeconds(3);

    @TempDir
    Path dir;

    private final CountDownLatch fallbackCalled = new CountDownLatch(1);

    private record StreamsOnly(String providerName, Flux<StreamChunk> answer) implements ProviderAdapter {
        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(answer);
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private Flux<StreamChunk> answerOf(String provider) {
        return "down".equals(provider)
                ? Flux.error(new ProviderStreamException(503, "provider_error", "down", true))
                : Flux.<StreamChunk>never().doOnSubscribe(called -> fallbackCalled.countDown());
    }

    private void assertSaysHowFarItCame(String code, Function<Flow.Publisher<StreamChunk>, ProviderResponse> reading) throws Exception {
        Path routing = Files.writeString(dir.resolve("routing.yaml"), """
                providers:
                  down: { type: scripted }
                  silent: { type: scripted }
                routes:
                  - alias: support
                    chain:
                      - { provider: down, model: m1 }
                      - { provider: silent, model: m2 }
                """);
        ProviderAdapterFactory scripted = (provider, context) -> "scripted".equals(provider.type())
                ? Optional.of(new StreamsOnly(provider.name(), answerOf(provider.name()))) : Optional.empty();

        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withPropertyValues("aether.routing.location=file:" + routing)
                .withBean(ProviderAdapterFactory.class, () -> scripted)
                .run(context -> assertThat(reading.apply(context.getBean(ChatStreamUseCase.class)
                        .stream(ChatCompletionRequest.builder("support").user("Hello?").streamed().build())))
                        .isInstanceOfSatisfying(ProviderError.class, error -> {
                            assertThat(error.errorCode()).isEqualTo(code);
                            assertThat(error.upstreamAttempts()).isEqualTo(3);
                            assertThat(error.failoverChain()).containsExactly("down", "silent");
                            assertThat(error.endedBy()).contains(new EndedBy("silent", "m2"));
                        }));
    }

    @Test
    void whenTheTimeAllowedIsOver() throws Exception {
        assertSaysHowFarItCame("stream_timeout", StreamCollector.ignoringText().within(LONG_ENOUGH_TO_REACH_THE_FALLBACK)::collect);
    }

    @Test
    void whenTheTimeAllowedIsOverAndNobodyWaits() throws Exception {
        assertSaysHowFarItCame("stream_timeout", stream -> StreamCollector.ignoringText().within(LONG_ENOUGH_TO_REACH_THE_FALLBACK)
                .collectAsync(stream).orTimeout(30, TimeUnit.SECONDS).join());
    }

    @Test
    void whenTheThreadThatReadsItIsInterrupted() throws Exception {
        assertSaysHowFarItCame("request_cancelled", stream -> {
            CompletableFuture<ProviderResponse> response = new CompletableFuture<>();
            Thread reader = Thread.ofVirtual().start(() -> response.complete(StreamCollector.ignoringText().collect(stream)));
            try {
                assertThat(fallbackCalled.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            reader.interrupt();
            return response.orTimeout(30, TimeUnit.SECONDS).join();
        });
    }
}
