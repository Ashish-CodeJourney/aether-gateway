package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #198: what loading a routing file does about providers whose
 * credentials are missing - one warning each, a status anyone can read,
 * and with {@code aether.routing.fail-on-missing-credentials} a refused
 * load.
 */
class RoutingPolicyRepositoryCredentialsTest {

    private static final String TWO_KEYLESS_ONE_KEYED = """
            providers:
              openai:
                type: openai
                baseUrl: https://8.8.8.8
                apiKeyEnvVar: OPENAI_API_KEY
              claude:
                type: anthropic
                baseUrl: https://8.8.8.8
                apiKeyEnvVar: ANTHROPIC_API_KEY
              local:
                type: echo
            routes: []
            """;

    private static final ProviderAdapter STUB_ADAPTER = new ProviderAdapter() {
        @Override
        public String providerName() {
            return "stub";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    };

    @TempDir
    Path tempDir;

    private final Set<String> unsetVariables = new HashSet<>(Set.of("OPENAI_API_KEY", "ANTHROPIC_API_KEY"));
    private final List<String> warnings = new ArrayList<>();

    private final Function<ProviderConfig, Optional<String>> missingCredentials = provider ->
            Optional.ofNullable(provider.apiKeyEnvVar())
                    .filter(unsetVariables::contains)
                    .map(variable -> "environment variable " + variable + " (apiKeyEnvVar) is not set");

    private RoutingLoadOptions options() {
        return RoutingLoadOptions.defaults().checkingCredentialsWith(missingCredentials).reportingWarningsTo(warnings::add).withoutResolvingHosts();
    }

    private Path routing(String yaml) throws IOException {
        return Files.writeString(tempDir.resolve("routing.yaml"), yaml);
    }

    @Test
    void loadingWarnsOncePerProviderWithNoCredentialsNamingTheProviderAndTheVariable() throws IOException {
        new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER, options());

        assertThat(warnings).hasSize(2);
        assertThat(warnings).anySatisfy(warning -> assertThat(warning)
                .contains("Provider 'openai' has no credentials: environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set")
                .contains("provider_credentials_missing")
                .contains("aether.routing.fail-on-missing-credentials"));
        assertThat(warnings).anySatisfy(warning -> assertThat(warning)
                .contains("Provider 'claude' has no credentials: environment variable ANTHROPIC_API_KEY (apiKeyEnvVar) is not set"));
    }

    @Test
    void theProvidersWithNoCredentialsCanBeReadBackAfterLoading() throws IOException {
        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER, options());

        assertThat(repository.providerProblems()).containsExactlyInAnyOrder(
                new ProviderProblem("openai", ProviderProblem.Kind.CREDENTIALS_MISSING, "environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set"),
                new ProviderProblem("claude", ProviderProblem.Kind.CREDENTIALS_MISSING, "environment variable ANTHROPIC_API_KEY (apiKeyEnvVar) is not set"));
    }

    @Test
    void theStatusFollowsACredentialThatAppearsWithoutAReload() throws IOException {
        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER, options());

        unsetVariables.remove("OPENAI_API_KEY");

        assertThat(repository.providerProblems()).extracting(ProviderProblem::provider).containsExactly("claude");
    }

    @Test
    void aReloadWarnsAgainForTheProvidersStillWithoutCredentials() throws IOException {
        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER, options());
        warnings.clear();
        unsetVariables.remove("OPENAI_API_KEY");

        repository.reload();

        assertThat(warnings).hasSize(1).first().asString().contains("Provider 'claude' has no credentials");
    }

    @Test
    void aFileWhoseProvidersAllHaveCredentialsLoadsQuietly() throws IOException {
        unsetVariables.clear();

        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER, options());

        assertThat(warnings).isEmpty();
        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void withFailOnMissingCredentialsTheLoadIsRefusedNamingEveryProviderAndVariable() throws IOException {
        Path path = routing(TWO_KEYLESS_ONE_KEYED);
        List<String> built = new ArrayList<>();

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> {
            built.add(cfg.name());
            return STUB_ADAPTER;
        }, options().failingOnMissingCredentials(true)))
                .isInstanceOf(MissingProviderCredentialsException.class)
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("aether.routing.fail-on-missing-credentials")
                .hasMessageContaining("provider 'openai': environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set")
                .hasMessageContaining("provider 'claude': environment variable ANTHROPIC_API_KEY (apiKeyEnvVar) is not set");
        assertThat(built).isEmpty();
    }

    @Test
    void withFailOnMissingCredentialsAReloadThatAddsAKeylessProviderIsRefusedAndThePreviousRoutingKeepsServing() throws IOException {
        Path path = routing("""
                providers:
                  local:
                    type: echo
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER,
                options().failingOnMissingCredentials(true));

        Files.writeString(path, TWO_KEYLESS_ONE_KEYED);

        assertThatThrownBy(repository::reload).isInstanceOf(MissingProviderCredentialsException.class);
        assertThat(repository.adapterFor("local")).isPresent();
        assertThat(repository.adapterFor("openai")).isEmpty();
    }

    @Test
    void withFailOnMissingCredentialsAFileWhoseProvidersAllHaveCredentialsLoads() throws IOException {
        unsetVariables.clear();

        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER,
                options().failingOnMissingCredentials(true));

        assertThat(repository.adapterFor("openai")).isPresent();
    }

    @Test
    void withoutACredentialCheckNothingIsReported() throws IOException {
        RoutingPolicyRepository repository = new RoutingPolicyRepository(routing(TWO_KEYLESS_ONE_KEYED), cfg -> STUB_ADAPTER);

        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void aHostedTypeAtATypedBaseUrlThatNamesNoKeyIsWarnedThatItIsCalledWithoutOne() throws IOException {
        Path routing = routing("""
                providers:
                  fast:
                    type: groq
                    baseUrl: https://8.8.8.8
                  named:
                    type: openai
                    baseUrl: https://8.8.8.8
                    apiKeyEnvVar: MY_KEY
                  stored:
                    type: openai
                    baseUrl: https://8.8.8.8
                    credentialsRef: team-key
                  server:
                    type: openai-compatible
                    baseUrl: https://8.8.8.8
                  hosted:
                    type: groq
                routes: []
                """);

        new RoutingPolicyRepository(routing, provider -> STUB_ADAPTER, options());

        assertThat(warnings).singleElement().asString()
                .isEqualTo("Provider 'fast' of type 'groq' sets 'baseUrl' and names no apiKeyEnvVar or credentialsRef, so it is"
                        + " called without a key: GROQ_API_KEY is used only with the default base URL. Name it with apiKeyEnvVar to send it,"
                        + " or ignore this for a server that needs no key.");
    }

    @Test
    void aBaseUrlThatIsTheDefaultAddressOrAnEmptyKeySettingAtItIsNotWarnedAsATypedOne() throws IOException {
        Path routing = routing("""
                providers:
                  copied:
                    type: groq
                    baseUrl: https://api.groq.com/openai/v1
                  emptied:
                    type: groq
                    apiKeyEnvVar:
                routes: []
                """);

        new RoutingPolicyRepository(routing, provider -> STUB_ADAPTER, options());

        assertThat(warnings).noneMatch(warning -> warning.contains("names no apiKeyEnvVar"));
    }
}
