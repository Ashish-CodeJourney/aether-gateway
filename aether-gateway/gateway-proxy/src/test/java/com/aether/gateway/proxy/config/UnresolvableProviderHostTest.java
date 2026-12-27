package com.aether.gateway.proxy.config;

import com.aether.gateway.admin.web.ProvidersController;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.RoutingReloadUseCase;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.SsrfProtectionException;
import com.aether.gateway.router.routing.UnresolvableProviderHostException;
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
 * Issue #199: the gateway starts while a provider's host does not
 * resolve, warns, serves from the next provider and shows the provider
 * as unverified in provider health and as a gauge. It used to refuse to
 * start. The host is the reserved {@code .invalid} name, which never
 * resolves, so this needs no network.
 */
@ExtendWith(OutputCaptureExtension.class)
class UnresolvableProviderHostTest {

    private static final String UNRESOLVABLE_THEN_LOCAL = """
            providers:
              primary:
                type: openai
                baseUrl: https://nonexistent-host.invalid/v1
              local:
                type: echo
            routes:
              - alias: chat
                chain:
                  - { provider: primary, model: gpt-4o-mini }
                  - { provider: local, model: echo-1 }
            """;

    private static ConfigurableApplicationContext start(Path tempDir, String routingYaml) throws IOException {
        Path routing = Files.writeString(tempDir.resolve("routing.yaml"), routingYaml);
        return new SpringApplicationBuilder(AetherGatewayApplication.class).profiles("lite").run("--server.port=0",
                "--aether.routing.config-path=" + routing,
                "--aether.cost-model.config-path=../cost-model.yaml",
                "--aether.lite.data-dir=" + tempDir.resolve("data"));
    }

    @Test
    void theGatewayStartsWarnsServesFromTheNextProviderAndShowsTheProviderAsUnverified(@TempDir Path tempDir, CapturedOutput output)
            throws IOException {
        try (ConfigurableApplicationContext context = start(tempDir, UNRESOLVABLE_THEN_LOCAL)) {
            ProviderResponse response = context.getBean("resilientRouter", ResilientRouter.class)
                    .complete(new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo("local");
                assertThat(completion.failoverChain()).containsExactly("primary", "local");
            });
            assertThat(output.getAll().split("Provider 'primary' base URL host could not be resolved: nonexistent-host.invalid\\.", -1))
                    .hasSize(2);

            Object health = context.getBean(ProvidersController.class).health().block().getBody();
            assertThat(health).asString()
                    .contains("provider=primary").contains("address=unverified")
                    .contains("addressDetail=Provider 'primary' base URL host could not be resolved: nonexistent-host.invalid");

            context.getBean(ProviderProblemMetricsPoller.class).pollProviderProblems();
            assertThat(context.getBean(MeterRegistry.class).get("aether_gateway_provider_address_unverified")
                    .tags("provider", "primary").gauge().value()).isEqualTo(1.0);
        }
    }

    @Test
    void anExplicitReloadIsStillRefusedWhileTheHostDoesNotResolve(@TempDir Path tempDir) throws IOException {
        try (ConfigurableApplicationContext context = start(tempDir, UNRESOLVABLE_THEN_LOCAL)) {
            assertThatThrownBy(context.getBean(RoutingReloadUseCase.class)::reload)
                    .isInstanceOf(UnresolvableProviderHostException.class)
                    .hasMessageContaining("nonexistent-host.invalid");
        }
    }

    @Test
    void aProviderOnAPrivateAddressStillStopsTheGateway(@TempDir Path tempDir) {
        assertThatThrownBy(() -> start(tempDir, UNRESOLVABLE_THEN_LOCAL.replace("https://nonexistent-host.invalid/v1", "http://10.1.2.3:8000/v1")))
                .rootCause()
                .isInstanceOf(SsrfProtectionException.class)
                .isNotInstanceOf(UnresolvableProviderHostException.class)
                .hasMessageContaining("10.1.2.3");
    }
}
