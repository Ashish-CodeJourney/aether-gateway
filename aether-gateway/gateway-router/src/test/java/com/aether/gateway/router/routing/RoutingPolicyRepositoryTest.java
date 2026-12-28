package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingPolicyRepositoryTest {

    @TempDir
    Path tempDir;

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

    private Path writeRoutingYaml(String yaml) throws IOException {
        Path path = tempDir.resolve("routing.yaml");
        Files.writeString(path, yaml);
        return path;
    }

    @Test
    void rejectsAConfigWhoseProviderBaseUrlResolvesToAPrivateAddress() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  evil:
                    baseUrl: http://10.0.0.5:8080
                    type: openai-compatible
                routes: []
                """);

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aRejectedReloadLeavesThePreviouslyLoadedGoodConfigServing() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);
        assertThat(repository.adapterFor("good")).isPresent();

        Files.writeString(path, """
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                  evil:
                    baseUrl: http://127.0.0.1:8080
                    type: openai-compatible
                routes: []
                """);

        assertThatThrownBy(repository::reload).isInstanceOf(SsrfProtectionException.class);
        assertThat(repository.adapterFor("good")).isPresent();
        assertThat(repository.adapterFor("evil")).isEmpty();
    }

    @Test
    void anEchoProviderMakesNoNetworkCallsSoNeedsNoBaseUrl() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  echo:
                    type: echo
                routes: []
                """);

        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);

        assertThat(repository.adapterFor("echo")).isPresent();
    }

    private static final String SELF_HOSTED_ROUTING = """
            providers:
              local-ollama:
                baseUrl: http://localhost:11434
                type: ollama
              local-vllm:
                baseUrl: http://10.20.3.4:8000/v1
                type: openai-compatible
            routes: []
            """;

    @Test
    void loadsSelfHostedProvidersWhoseHostsTheOperatorAllowListed() throws IOException {
        Path path = writeRoutingYaml(SELF_HOSTED_ROUTING);

        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("localhost,10.20.0.0/16"));

        assertThat(repository.adapterFor("local-ollama")).isPresent();
        assertThat(repository.adapterFor("local-vllm")).isPresent();
    }

    @Test
    void stillRejectsASelfHostedProviderWhoseHostIsNotOnTheAllowList() throws IOException {
        Path path = writeRoutingYaml(SELF_HOSTED_ROUTING);

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("localhost")))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("local-vllm");
        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aReloadAppliesTheSameAllowListAsStartup() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("localhost"));

        Files.writeString(path, """
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                  local-ollama:
                    baseUrl: http://localhost:11434
                    type: ollama
                routes: []
                """);
        repository.reload();
        assertThat(repository.adapterFor("local-ollama")).isPresent();

        Files.writeString(path, """
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                  unlisted:
                    baseUrl: http://127.0.0.1:11434
                    type: ollama
                routes: []
                """);
        assertThatThrownBy(repository::reload).isInstanceOf(SsrfProtectionException.class);
        assertThat(repository.adapterFor("local-ollama")).isPresent();
        assertThat(repository.adapterFor("unlisted")).isEmpty();
    }

    @Test
    void noAllowListLetsAProviderPointAtACloudMetadataAddress() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  metadata:
                    baseUrl: http://169.254.169.254/latest
                    type: openai-compatible
                routes: []
                """);

        assertThatThrownBy(() -> new RoutingPolicyRepository(
                path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("0.0.0.0/0,169.254.169.254")))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("cannot be allow-listed");
    }

    @Test
    void aProviderOfACustomTypeThatAnswersInProcessNeedsNoBaseUrl() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  in-process:
                    type: fake-test
                routes: []
                """);

        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);

        assertThat(repository.adapterFor("in-process")).isPresent();
    }

    @Test
    void aProviderOfACustomTypeThatNamesABaseUrlIsStillCheckedForPrivateAddresses() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  custom:
                    type: fake-test
                    baseUrl: http://10.0.0.5:8080
                routes: []
                """);

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER))
                .isInstanceOf(SsrfProtectionException.class);
    }

    @Test
    void aBuiltInNetworkProviderWithNoBaseUrlIsStillRefusedBeforeAnyAdapterIsBuilt() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  self-hosted:
                    type: openai-compatible
                routes: []
                """);
        java.util.List<String> built = new java.util.ArrayList<>();

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> {
            built.add(cfg.name());
            return STUB_ADAPTER;
        })).isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'self-hosted' of type 'openai-compatible' requires 'baseUrl'");
        assertThat(built).isEmpty();
    }

    @Test
    void aReloadWhoseAdapterCannotBeBuiltLeavesThePreviousRoutesAndAdaptersServing() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    type: echo
                routes:
                  - alias: before
                    chain:
                      - provider: good
                        model: m1
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> {
            if ("unbuildable".equals(cfg.name())) {
                throw new IllegalArgumentException("Provider 'unbuildable' has unknown type 'fake-tset'");
            }
            return STUB_ADAPTER;
        });

        Files.writeString(path, """
                providers:
                  good:
                    type: echo
                  unbuildable:
                    type: fake-tset
                routes:
                  - alias: after
                    chain:
                      - provider: unbuildable
                        model: m1
                """);

        assertThatThrownBy(repository::reload).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("fake-tset");
        assertThat(repository.routeFor("before")).isPresent();
        assertThat(repository.routeFor("after")).isEmpty();
        assertThat(repository.adapterFor("good")).isPresent();
        assertThat(repository.adapterFor("unbuildable")).isEmpty();
    }

    private static final String CUSTOM_TYPE_ON_A_PRIVATE_ADDRESS = """
            providers:
              in-house:
                type: fake-test
                baseUrl: http://10.20.3.4:8000
            routes: []
            """;

    @Test
    void aCustomTypeProviderOnAPrivateAddressLoadsOnlyWhenTheOperatorAllowListedItsHost() throws IOException {
        Path path = writeRoutingYaml(CUSTOM_TYPE_ON_A_PRIVATE_ADDRESS);

        RoutingPolicyRepository allowed = new RoutingPolicyRepository(
                path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("10.20.0.0/16"));

        assertThat(allowed.adapterFor("in-house")).isPresent();
        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER, AllowedProviderHosts.parse("localhost")))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("in-house");
    }

    @Test
    void noAllowListLetsACustomTypeProviderPointAtACloudMetadataAddress() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  in-house:
                    type: fake-test
                    baseUrl: http://169.254.169.254/latest
                routes: []
                """);
        java.util.List<String> built = new java.util.ArrayList<>();

        assertThatThrownBy(() -> new RoutingPolicyRepository(path, cfg -> {
            built.add(cfg.name());
            return STUB_ADAPTER;
        }, AllowedProviderHosts.parse("0.0.0.0/0,169.254.169.254")))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("cannot be allow-listed");
        assertThat(built).isEmpty();
    }

    @Test
    void aReloadThatDropsARequiredProviderSettingIsRejectedAndThePreviousConfigKeepsServing() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);

        Files.writeString(path, """
                providers:
                  good:
                    type: openai-compatible
                  added:
                    baseUrl: https://8.8.4.4
                    type: openai-compatible
                routes: []
                """);

        assertThatThrownBy(repository::reload)
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'good' of type 'openai-compatible' requires 'baseUrl'");
        assertThat(repository.adapterFor("good")).isPresent();
        assertThat(repository.adapterFor("added")).isEmpty();
    }

    @Test
    void anUnknownProviderTypeIsARoutingConfigurationError() {
        assertThat(new UnknownProviderTypeException("p", "antropic", java.util.List.of("anthropic")))
                .isInstanceOf(RoutingConfigurationException.class);
    }

    @Test
    void reportsEachProvidersOwnLimitsAndAppliesAChangeToThemOnReload() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                    timeouts: { response: 30s }
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);
        assertThat(repository.timeoutsFor("good").get(com.aether.gateway.core.domain.timeout.UpstreamLimit.RESPONSE))
                .contains(java.time.Duration.ofSeconds(30));
        assertThat(repository.timeoutsFor("unknown").isEmpty()).isTrue();

        Files.writeString(path, """
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                    timeouts: { response: 45s }
                routes: []
                """);
        repository.reload();

        assertThat(repository.timeoutsFor("good").get(com.aether.gateway.core.domain.timeout.UpstreamLimit.RESPONSE))
                .contains(java.time.Duration.ofSeconds(45));
    }

    @Test
    void aReloadWithAnInvalidLimitIsRejectedAndThePreviousLimitsKeepServing() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                    timeouts: { response: 30s }
                routes: []
                """);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(path, cfg -> STUB_ADAPTER);

        Files.writeString(path, """
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                    timeouts: { response: 0s }
                routes: []
                """);

        assertThatThrownBy(repository::reload)
                .isInstanceOf(RoutingConfigurationException.class)
                .hasMessageContaining("Provider 'good'")
                .hasMessageContaining("timeouts.response");
        assertThat(repository.timeoutsFor("good").get(com.aether.gateway.core.domain.timeout.UpstreamLimit.RESPONSE))
                .contains(java.time.Duration.ofSeconds(30));
    }

    @Test
    void theAdapterFactoryIsHandedEachProvidersLimitsSoItsConnectionsUseThem() throws IOException {
        Path path = writeRoutingYaml("""
                providers:
                  good:
                    baseUrl: https://8.8.8.8
                    type: openai-compatible
                    timeouts: { connect: 2s }
                routes:
                  - alias: deep
                    chain:
                      - { provider: good, model: m }
                    timeouts: { response: 10m }
                """);
        java.util.List<ProviderConfig> built = new java.util.ArrayList<>();

        new RoutingPolicyRepository(path, cfg -> {
            built.add(cfg);
            return STUB_ADAPTER;
        });

        var connection = built.getFirst().timeouts().connection(com.aether.gateway.core.domain.timeout.UpstreamTimeouts.DEFAULTS);
        assertThat(connection.connect()).isEqualTo(java.time.Duration.ofSeconds(2));
        assertThat(connection.response()).isEqualTo(java.time.Duration.ofMinutes(10));
    }
}
