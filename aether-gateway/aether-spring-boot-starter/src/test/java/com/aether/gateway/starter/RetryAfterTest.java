package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** The starter honours a provider's wait up to {@code aether.routing.retry-after.max-wait}. */
class RetryAfterTest {

    private static final Duration ASKS_FOR = Duration.ofMillis(100);

    private final AtomicInteger calls = new AtomicInteger();
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
            .withBean(ProviderAdapterFactory.class, () -> (provider, context) ->
                    "busy-test".equals(provider.type()) ? Optional.of(busy(provider.name())) : Optional.empty());

    @TempDir
    Path tempDir;

    private ProviderAdapter busy(String name) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                calls.incrementAndGet();
                return UpstreamFailure.httpStatus(429, "busy").withRetryAfter(Optional.of(ASKS_FOR)).asProviderError();
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private String routing() throws IOException {
        return "aether.routing.location=file:" + Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  busy:
                    type: busy-test
                routes:
                  - alias: busy
                    chain:
                      - { provider: busy, model: m1 }
                """);
    }

    private static ProviderResponse chat(ChatCompletionUseCase chat) {
        return chat.complete(new ChatCompletionRequest("busy", List.of(new ChatMessage("user", "hello")), false));
    }

    @Test
    void byDefaultAShortWaitIsWaitedForAndTheErrorCarriesWhatIsLeft() throws IOException {
        runner.withPropertyValues(routing()).run(context -> {
            ProviderResponse outcome = chat(context.getBean(ChatCompletionUseCase.class));

            assertThat(calls).hasValue(2);
            assertThat(outcome).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.retryAfter()).hasValueSatisfying(left -> assertThat(left).isPositive().isLessThanOrEqualTo(ASKS_FOR)));
        });
    }

    @Test
    void aWaitLongerThanTheConfiguredLongestIsNotWaitedFor() throws IOException {
        runner.withPropertyValues(routing(), "aether.routing.retry-after.max-wait=50ms").run(context -> {
            chat(context.getBean(ChatCompletionUseCase.class));

            assertThat(calls).hasValue(1);
        });
    }

    @Test
    void aLongestWaitWithoutAUnitStopsTheApplicationFromStarting() {
        runner.withPropertyValues("aether.routing.retry-after.max-wait=10")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("aether.routing.retry-after.max-wait")
                        .hasMessageContaining("unit"));
    }
}
