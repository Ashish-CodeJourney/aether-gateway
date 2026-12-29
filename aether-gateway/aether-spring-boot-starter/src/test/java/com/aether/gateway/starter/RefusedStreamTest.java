package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** A stream that is refused is told apart from an answer the same way as any other failure: it is collected as an error, never thrown. */
class RefusedStreamTest {

    private enum Refused {
        BY_THE_ROUTER_FOR_AN_UNKNOWN_ROUTE("unknown_route", ChatCompletionRequest.builder("nowhere").user("Hello?")
                .streamed().build()),
        BY_THE_ROUTER_FOR_A_STRICT_PARAMETER("unsupported_parameter", ChatCompletionRequest.builder("echo").user("Hello?")
                .topK(3).strictParameters().streamed().build()),
        BY_A_PROVIDER_WITHOUT_TOOLS(ToolsNotSupportedException.ERROR_CODE, ChatCompletionRequest.builder("no-tools").user("Hello?")
                .tool("lookup", "Look something up", "{\"type\":\"object\"}").streamed().build());

        private final String code;
        private final ChatCompletionRequest request;

        Refused(String code, ChatCompletionRequest request) {
            this.code = code;
            this.request = request;
        }
    }

    private record WithoutTools(String providerName) implements ProviderAdapter {
        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new ToolsNotSupportedException(providerName);
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return ToolsNotSupportedException.asProviderError(providerName);
        }
    }

    @TempDir
    Path dir;

    @ParameterizedTest
    @EnumSource(Refused.class)
    void isCollectedAsTheErrorItWasRefusedWith(Refused refused) throws Exception {
        Path routing = Files.writeString(dir.resolve("routing.yaml"), """
                providers:
                  echo: { type: echo }
                  toolless: { type: without-tools }
                routes:
                  - { alias: echo, chain: [ { provider: echo, model: m } ] }
                  - { alias: no-tools, chain: [ { provider: toolless, model: m } ] }
                """);
        ProviderAdapterFactory withoutTools = (provider, context) -> "without-tools".equals(provider.type())
                ? Optional.of(new WithoutTools(provider.name())) : Optional.empty();

        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withPropertyValues("aether.routing.location=file:" + routing)
                .withBean(ProviderAdapterFactory.class, () -> withoutTools)
                .run(context -> {
                    ChatStreamUseCase streams = context.getBean(ChatStreamUseCase.class);
                    StreamCollector collector = StreamCollector.ignoringText();

                    ProviderResponse waitedFor = collector.collect(streams.stream(refused.request));
                    ProviderResponse notWaitedFor = collector.collectAsync(streams.stream(refused.request)).get(20, TimeUnit.SECONDS);

                    assertThat(List.of(waitedFor, notWaitedFor)).allSatisfy(response ->
                            assertThat(response).isInstanceOfSatisfying(ProviderError.class, error -> {
                                assertThat(error.errorCode()).isEqualTo(refused.code);
                                assertThat(error.retryable()).isFalse();
                                assertThat(error.httpStatus()).isBetween(400, 499);
                            }));
                });
    }
}
