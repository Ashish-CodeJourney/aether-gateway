package com.aether.gateway.proxy.config;

import com.aether.gateway.admin.web.ProvidersController;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.MissingProviderCredentialsException;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #198: the gateway starts on a routing file naming a key
 * variable that is not set, warns once per provider, serves from the
 * next provider and shows the gap in provider health and as a gauge.
 * With {@code aether.routing.fail-on-missing-credentials} it does not
 * start. The variable named here is one no environment sets.
 */
@ExtendWith(OutputCaptureExtension.class)
class MissingProviderCredentialsTest {

    private static final String UNSET_VARIABLE = "AETHER_TEST_ISSUE_198_NEVER_SET";

    private static final String KEYLESS_THEN_LOCAL = """
            providers:
              keyless:
                type: openai
                baseUrl: https://8.8.8.8
                apiKeyEnvVar: %s
              local:
                type: echo
            routes:
              - alias: chat
                chain:
                  - { provider: keyless, model: gpt-4o-mini }
                  - { provider: local, model: echo-1 }
            """.formatted(UNSET_VARIABLE);

    private static ConfigurableApplicationContext start(Path tempDir, String... extraArguments) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), KEYLESS_THEN_LOCAL);
        List<String> arguments = new java.util.ArrayList<>(List.of("--server.port=0",
                "--aether.routing.config-path=" + routing,
                "--aether.cost-model.config-path=../cost-model.yaml",
                "--aether.lite.data-dir=" + tempDir.resolve("data")));
        arguments.addAll(List.of(extraArguments));
        return new SpringApplicationBuilder(AetherGatewayApplication.class).profiles("lite").run(arguments.toArray(String[]::new));
    }

    @Test
    void theGatewayStartsWarnsOnceServesFromTheNextProviderAndShowsTheGap(@TempDir Path tempDir, CapturedOutput output) throws IOException {
        try (ConfigurableApplicationContext context = start(tempDir)) {
            ProviderResponse response = context.getBean("resilientRouter", ResilientRouter.class)
                    .complete(new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo("local");
                assertThat(completion.failoverChain()).containsExactly("keyless", "local");
            });
            assertThat(output.getAll().split("Provider 'keyless' has no credentials: environment variable "
                    + UNSET_VARIABLE + " \\(apiKeyEnvVar\\) is not set", -1)).hasSize(2);

            Object health = context.getBean(ProvidersController.class).health().block().getBody();
            assertThat(health).asString()
                    .contains("provider=keyless").contains("credentials=missing")
                    .contains("credentialsDetail=environment variable " + UNSET_VARIABLE + " (apiKeyEnvVar) is not set")
                    .contains("provider=local");

            context.getBean(ProviderCredentialMetricsPoller.class).pollProviderCredentials();
            assertThat(context.getBean(MeterRegistry.class).get("aether_gateway_provider_credentials_missing")
                    .tags("provider", "keyless").gauge().value()).isEqualTo(1.0);
        }
    }

    @Test
    void withFailOnMissingCredentialsTheGatewayDoesNotStart(@TempDir Path tempDir) {
        assertThatThrownBy(() -> start(tempDir, "--aether.routing.fail-on-missing-credentials=true"))
                .rootCause()
                .isInstanceOf(MissingProviderCredentialsException.class)
                .hasMessageContaining("aether.routing.fail-on-missing-credentials")
                .hasMessageContaining("provider 'keyless': environment variable " + UNSET_VARIABLE + " (apiKeyEnvVar) is not set");
    }
}
