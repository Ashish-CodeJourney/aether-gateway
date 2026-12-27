package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.router.routing.SsrfProtectionException;
import com.aether.gateway.router.routing.UnresolvableProviderHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #199: an application starts while a provider's host does not
 * resolve - no network, a DNS outage, one vendor's name gone - and the
 * rest of the chain serves. It used to fail to start. The host is the
 * reserved {@code .invalid} name, which never resolves, so this needs
 * no network and passes without one.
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

    @TempDir
    Path tempDir;

    private ApplicationContextRunner runner(String routing) throws IOException {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withPropertyValues("aether.routing.location=file:" + Files.writeString(tempDir.resolve("routing.yaml"), routing));
    }

    @Test
    void theApplicationStartsWarnsAndServesFromTheNextProvider(CapturedOutput output) throws IOException {
        runner(UNRESOLVABLE_THEN_LOCAL).run(context -> {
            assertThat(context).hasNotFailed();

            ProviderResponse response = context.getBean(ChatCompletionUseCase.class)
                    .complete(new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo("local");
                assertThat(completion.failoverChain()).containsExactly("primary", "local");
            });
            assertThat(output.getAll().split("Provider 'primary' base URL host could not be resolved: nonexistent-host.invalid\\.", -1))
                    .hasSize(2);
            assertThat(output.getAll()).contains("WARN").contains("kept but unverified");
        });
    }

    @Test
    void theUnverifiedProviderCanBeReadFromTheRoutingBean() throws IOException {
        runner(UNRESOLVABLE_THEN_LOCAL).run(context -> assertThat(context.getBean(RoutingPolicyRepository.class).providerProblems())
                .containsExactly(new ProviderProblem("primary", ProviderProblem.Kind.ADDRESS_UNVERIFIED,
                        "Provider 'primary' base URL host could not be resolved: nonexistent-host.invalid")));
    }

    @Test
    void reloadingFromApplicationCodeStaysStrict() throws IOException {
        runner(UNRESOLVABLE_THEN_LOCAL).run(context -> assertThatThrownBy(context.getBean(RoutingPolicyRepository.class)::reload)
                .isInstanceOf(UnresolvableProviderHostException.class)
                .hasMessageContaining("nonexistent-host.invalid"));
    }

    @Test
    void aProviderOnAPrivateAddressStillStopsTheApplication() throws IOException {
        runner(UNRESOLVABLE_THEN_LOCAL.replace("https://nonexistent-host.invalid/v1", "http://10.1.2.3:8000/v1")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(SsrfProtectionException.class)
                    .isNotInstanceOf(UnresolvableProviderHostException.class)
                    .hasMessageContaining("10.1.2.3");
        });
    }
}
