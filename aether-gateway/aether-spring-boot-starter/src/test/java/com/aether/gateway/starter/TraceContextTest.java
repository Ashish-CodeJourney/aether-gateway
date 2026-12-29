package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An application's current observation is current where its providers are
 * called, so the span of the HTTP call belongs to the application's
 * trace, also in an application that has no OpenTelemetry.
 */
@ExtendWith(OutputCaptureExtension.class)
class TraceContextTest {

    @TempDir
    Path tempDir;

    private final ObservationRegistry registry = ObservationRegistry.create();
    private final List<Observation> seen = new CopyOnWriteArrayList<>();

    private ProviderAdapter watching(String name) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                seen.add(registry.getCurrentObservation());
                return UpstreamFailure.httpStatus(503, "down").asProviderError();
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.defer(() -> {
                    seen.add(registry.getCurrentObservation());
                    return Flux.<ProviderResponse.StreamChunk>error(UpstreamFailure.httpStatus(503, "down").asStreamException());
                }));
            }
        };
    }

    @Test
    void everyCallAndEveryRetryOfItIsMadeInTheObservationOfTheApplication(CapturedOutput log) throws IOException {
        assertThatThrownBy(() -> Class.forName("io.opentelemetry.context.Context")).as("this application has no OpenTelemetry")
                .isInstanceOf(ClassNotFoundException.class);
        registry.observationConfig().observationHandler(context -> true);
        String routing = "aether.routing.location=file:" + Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  first:
                    type: watching-test
                  second:
                    type: watching-test
                routes:
                  - alias: chat
                    chain:
                      - { provider: first, model: m1 }
                      - { provider: second, model: m1 }
                """);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withBean(ProviderAdapterFactory.class, () -> (provider, context) ->
                        "watching-test".equals(provider.type()) ? Optional.of(watching(provider.name())) : Optional.empty())
                .withPropertyValues(routing)
                .run(context -> {
                    Observation request = Observation.start("application", registry);
                    ChatCompletionRequest chat = new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false);

                    request.scoped(() -> context.getBean(ChatCompletionUseCase.class).complete(chat));
                    int calls = seen.size();
                    request.scoped(() -> JdkFlowAdapter.flowPublisherToFlux(context.getBean(ChatStreamUseCase.class).stream(chat))
                            .onErrorResume(failed -> Flux.empty()).blockLast(Duration.ofSeconds(30)));
                    request.stop();

                    assertThat(calls).as("both providers were called, with retries").isGreaterThan(2);
                    assertThat(seen).as("and the stream called them too").hasSizeGreaterThan(calls).containsOnly(request);
                });

        assertThat(log.getAll()).doesNotContain("could not be carried");
    }
}
