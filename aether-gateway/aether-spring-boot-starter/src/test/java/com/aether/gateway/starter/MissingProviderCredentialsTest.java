package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.router.routing.MissingProviderCredentialsException;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #198: an application whose routing.yaml names a key variable
 * that is not set still starts, says so once per provider, and serves
 * from the next provider in the chain. It used to start silently, send
 * the request with no key and return the provider's 401 without trying
 * the fallback. With {@code aether.routing.fail-on-missing-credentials}
 * it does not start.
 */
@ExtendWith(OutputCaptureExtension.class)
class MissingProviderCredentialsTest {

    private static final String KEYLESS_THEN_LOCAL = """
            providers:
              keyless:
                type: openai
                baseUrl: https://8.8.8.8
                apiKeyEnvVar: SUPPORT_OPENAI_KEY
              local:
                type: echo
            routes:
              - alias: chat
                chain:
                  - { provider: keyless, model: gpt-4o-mini }
                  - { provider: local, model: echo-1 }
            """;

    @TempDir
    Path tempDir;

    private ApplicationContextRunner runner(Map<String, String> environment) throws IOException {
        return runner(environment, KEYLESS_THEN_LOCAL);
    }

    private ApplicationContextRunner runner(Map<String, String> environment, String routing) throws IOException {
        ProviderAdapterContext hermetic = ProviderAdapterResolver.systemContext().withEnvironment(environment);
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                .withBean(ProviderAdapterContext.class, () -> hermetic)
                .withPropertyValues("aether.routing.location=file:" + Files.writeString(tempDir.resolve("routing.yaml"), routing));
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("chat", List.of(new ChatMessage("user", "hello")), false);
    }

    @Test
    void theApplicationStartsWarnsOncePerProviderAndServesFromTheNextOne(CapturedOutput output) throws IOException {
        runner(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();

            ProviderResponse response = context.getBean(ChatCompletionUseCase.class).complete(chat());

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo("local");
                assertThat(completion.failoverChain()).containsExactly("keyless", "local");
            });
            assertThat(output.getAll().split("Provider 'keyless' has no credentials: "
                    + "environment variable SUPPORT_OPENAI_KEY \\(apiKeyEnvVar\\) is not set", -1)).hasSize(2);
            assertThat(output.getAll()).contains("WARN");
        });
    }

    @Test
    void theProvidersWithNoCredentialsCanBeReadFromTheRoutingBean() throws IOException {
        runner(Map.of()).run(context -> assertThat(context.getBean(RoutingPolicyRepository.class).providerProblems())
                .containsExactly(new ProviderProblem("keyless", ProviderProblem.Kind.CREDENTIALS_MISSING,
                        "environment variable SUPPORT_OPENAI_KEY (apiKeyEnvVar) is not set")));
    }

    @Test
    void whenItIsTheOnlyProviderTheCallerGetsCredentialsMissingNotAnUpstream401() throws IOException {
        String keylessOnly = """
                providers:
                  keyless:
                    type: openai
                    baseUrl: https://8.8.8.8
                    apiKeyEnvVar: SUPPORT_OPENAI_KEY
                routes:
                  - alias: chat
                    chain:
                      - { provider: keyless, model: gpt-4o-mini }
                """;

        runner(Map.of(), keylessOnly).run(context ->
                assertThat(context.getBean(ChatCompletionUseCase.class).complete(chat()))
                        .isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
                            assertThat(error.httpStatus()).isEqualTo(401);
                            assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
                            assertThat(error.message()).isEqualTo("No credentials configured for provider 'keyless'");
                        }));
    }

    @Test
    void withFailOnMissingCredentialsTheApplicationDoesNotStart() throws IOException {
        runner(Map.of()).withPropertyValues("aether.routing.fail-on-missing-credentials=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(MissingProviderCredentialsException.class)
                    .hasMessageContaining("aether.routing.fail-on-missing-credentials")
                    .hasMessageContaining("provider 'keyless': environment variable SUPPORT_OPENAI_KEY (apiKeyEnvVar) is not set");
        });
    }

    @Test
    void withFailOnMissingCredentialsAnApplicationWhoseKeysAreAllSetStartsQuietly(CapturedOutput output) throws IOException {
        runner(Map.of("SUPPORT_OPENAI_KEY", "sk-test-value")).withPropertyValues("aether.routing.fail-on-missing-credentials=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RoutingPolicyRepository.class).providerProblems()).isEmpty();
                    assertThat(output.getAll()).doesNotContain("has no credentials").doesNotContain("sk-test-value");
                });
    }

    @Test
    void aStoredCredentialThatCannotBeReadIsReportedTheSameWay() throws IOException {
        String storedOnly = """
                providers:
                  stored:
                    type: openai
                    credentialsRef: team-key
                routes: []
                """;

        runner(Map.of(), storedOnly).withPropertyValues("aether.routing.fail-on-missing-credentials=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("provider 'stored': stored credential 'team-key' (credentialsRef) cannot be read");
        });
    }
}
