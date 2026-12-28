package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.credentials.BringYourOwnKeyProviderAdapter;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.routing.AddressCheckedProviderAdapter;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #198: the routing file {@link ProviderAdapterWiringCharacterisationTest}
 * pins, loaded with none of the variables it names set. The gateway
 * still starts; each provider that names a variable, itself or by its
 * type's default, is replaced by one that never calls upstream, and the
 * ones that name nothing or use an ambient credential source are built
 * as before. The Spring Boot starter's test of the same name pins the
 * same split.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, ProviderAdapterWiringWithoutCredentialsCharacterisationTest.NoVariableSet.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/every-provider-type-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
        })
@ActiveProfiles("lite")
class ProviderAdapterWiringWithoutCredentialsCharacterisationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class NoVariableSet {

        @Bean
        ProviderAdapterContext noVariableSet() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of());
        }
    }

    @Autowired
    private RoutingPolicyRepository routing;

    @ParameterizedTest
    @ValueSource(strings = {"azure-api-key", "bedrock-static", "bedrock-converse", "vertex-static",
            "gemini-at-its-own-endpoint", "anthropic-at-its-own-endpoint", "openai-at-its-own-endpoint",
            "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere"})
    void aProviderWhoseCredentialVariablesAreUnsetIsReplacedByOneThatNeverCallsUpstream(String provider) {
        assertThat(providerDefault(provider)).isExactlyInstanceOf(CredentialsMissingProviderAdapter.class);
        assertThat(unguarded(provider).invoke(chat()))
                .isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
                    assertThat(error.httpStatus()).isEqualTo(401);
                    assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"untyped", "mock", "echo", "ollama", "gemini", "anthropic", "openai", "openai-compatible",
            "azure-managed-identity", "bedrock-default-chain", "vertex-claude", "vertex-gemini"})
    void aProviderThatNamesNoVariableOrUsesAnAmbientSourceIsBuiltAsBefore(String provider) {
        assertThat(providerDefault(provider)).isNotInstanceOf(CredentialsMissingProviderAdapter.class);
    }

    @Test
    void theStatusNamesEveryProviderWithNoCredentialsAndNoOther() {
        assertThat(routing.providerProblems())
                .filteredOn(problem -> problem.kind() == ProviderProblem.Kind.CREDENTIALS_MISSING)
                .extracting(ProviderProblem::provider).containsExactlyInAnyOrder(
                "azure-api-key", "bedrock-static", "bedrock-converse", "vertex-static",
                "gemini-at-its-own-endpoint", "anthropic-at-its-own-endpoint", "openai-at-its-own-endpoint",
                "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere", "stored");
    }

    private ProviderAdapter providerDefault(String provider) {
        ProviderAdapter unguarded = unguarded(provider);
        return unguarded instanceof BringYourOwnKeyProviderAdapter
                ? (ProviderAdapter) ReflectionTestUtils.getField(unguarded, "providerDefault")
                : unguarded;
    }

    /** Issue #199: what the address check lets calls through to, so this test does not depend on DNS. */
    private ProviderAdapter unguarded(String provider) {
        ProviderAdapter registered = routing.adapterFor(provider).orElseThrow();
        return registered instanceof AddressCheckedProviderAdapter checked ? checked.delegate() : registered;
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }
}
