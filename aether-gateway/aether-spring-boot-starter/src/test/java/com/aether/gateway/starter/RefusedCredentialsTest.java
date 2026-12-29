package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** An application's operator reads in the log that a provider no longer accepts its key, although requests are still answered. */
@ExtendWith(OutputCaptureExtension.class)
class RefusedCredentialsTest {

    @TempDir
    Path tempDir;

    private static ProviderAdapter provider(String name) {
        return new ProviderAdapter() {
            @Override
            public String providerName() {
                return name;
            }

            @Override
            public ProviderResponse invoke(ChatCompletionRequest request) {
                return UpstreamFailure.httpStatus(401, "bad key sk-secret").asProviderError();
            }

            @Override
            public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @Test
    void theRequestIsServedByTheNextProviderAndTheLogNamesTheOneThatRefused(CapturedOutput log) throws IOException {
        String routing = "aether.routing.location=file:" + Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  expired-key:
                    type: refusing-test
                  echo:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: expired-key, model: m1 }
                      - { provider: echo, model: echo-1 }
                """);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withBean(ProviderAdapterFactory.class, () -> (provider, context) ->
                        "refusing-test".equals(provider.type()) ? Optional.of(provider(provider.name())) : Optional.empty())
                .withPropertyValues(routing)
                .run(context -> {
                    ProviderResponse outcome = context.getBean(ChatCompletionUseCase.class)
                            .complete(new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false));

                    assertThat(outcome).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                            completion -> assertThat(completion.servedByProvider()).isEqualTo("echo"));
                });

        assertThat(log.getAll()).contains("'expired-key' refused the gateway's credentials (status 401)").doesNotContain("sk-secret");
    }
}
