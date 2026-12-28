package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.credentials.BringYourOwnKeyProviderAdapter;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.credentials.StoredCredentialProviderAdapter;
import com.aether.gateway.router.routing.AddressCheckedProviderAdapter;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #170: pins which adapter the gateway builds for every provider
 * type in routing.yaml, which ones a key can bring its own credential
 * to, and where the Anthropic defaults reach, so the wiring can move
 * without changing what a routing file means. Base URLs are public IP
 * literals because the gateway refuses private addresses at load, so
 * nothing here opens a connection. The one deliberate change since: an
 * unrecognised type used to be built as the mock adapter and now stops
 * the gateway from loading the file (see {@link UnknownProviderTypeTest}).
 * Since issue #198 a provider whose credential variables are unset is
 * replaced by one that never calls upstream, so every variable the file
 * names is set here; {@link ProviderAdapterWiringWithoutCredentialsCharacterisationTest}
 * pins the same file with none set.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, ProviderAdapterWiringCharacterisationTest.EveryVariableSet.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/every-provider-type-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
                "aether.providers.anthropic.default-max-tokens=1234",
                "aether.providers.anthropic.auto-cache-system-min-chars=77",
        })
@ActiveProfiles("lite")
class ProviderAdapterWiringCharacterisationTest {

    /** Every variable a provider in the routing file names, itself or by its type's default. */
    static final Map<String, String> EVERY_VARIABLE = Map.ofEntries(
            Map.entry("AZURE_OPENAI_API_KEY", "k"), Map.entry("AWS_ACCESS_KEY_ID", "AKID"), Map.entry("AWS_SECRET_ACCESS_KEY", "s"),
            Map.entry("OPENROUTER_API_KEY", "k"), Map.entry("MISTRAL_API_KEY", "k"), Map.entry("DEEPSEEK_API_KEY", "k"),
            Map.entry("XAI_API_KEY", "k"), Map.entry("TOGETHER_API_KEY", "k"), Map.entry("GROQ_API_KEY", "k"),
            Map.entry("COHERE_API_KEY", "k"), Map.entry("OPENAI_API_KEY", "k"), Map.entry("ANTHROPIC_API_KEY", "k"),
            Map.entry("GEMINI_API_KEY", "k"));

    @TestConfiguration(proxyBeanMethods = false)
    static class EveryVariableSet {

        @Bean
        ProviderAdapterContext everyVariableSet() {
            return ProviderAdapterResolver.systemContext().withEnvironment(EVERY_VARIABLE);
        }
    }

    private static final boolean BRINGS_OWN_KEY = true;
    private static final boolean GATEWAY_KEY_ONLY = false;

    @Autowired
    private RoutingPolicyRepository routing;

    static Stream<Arguments> adapterForEveryProvider() {
        return Stream.of(
                Arguments.of("untyped", MockProviderAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("mock", MockProviderAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("echo", EchoProviderAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("ollama", OllamaAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("gemini", GeminiAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("anthropic", AnthropicAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("openai", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("openai-compatible", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("gemini-at-its-own-endpoint", GeminiAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("anthropic-at-its-own-endpoint", AnthropicAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("openai-at-its-own-endpoint", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("azure-api-key", AzureOpenAiAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("azure-managed-identity", AzureOpenAiAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("bedrock-static", BedrockAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("bedrock-default-chain", BedrockAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("bedrock-converse", BedrockConverseAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("vertex-claude", VertexAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("vertex-static", CredentialsMissingProviderAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("vertex-gemini", VertexAdapter.class, GATEWAY_KEY_ONLY),
                Arguments.of("openrouter", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("mistral", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("deepseek", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("xai", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("together", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("groq", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("cohere", OpenAiCompatibleAdapter.class, BRINGS_OWN_KEY),
                Arguments.of("stored", StoredCredentialProviderAdapter.class, BRINGS_OWN_KEY));
    }

    @ParameterizedTest
    @MethodSource("adapterForEveryProvider")
    void everyProviderInARoutingFileGetsTheAdapterOfItsType(String provider, Class<? extends ProviderAdapter> adapterType,
                                                            boolean bringsOwnKey) {
        ProviderAdapter registered = routing.adapterFor(provider).orElseThrow();

        assertThat(registered.providerName()).isEqualTo(provider);
        assertThat(unguarded(registered) instanceof BringYourOwnKeyProviderAdapter).isEqualTo(bringsOwnKey);
        assertThat(providerDefault(registered)).isExactlyInstanceOf(adapterType);
    }

    @ParameterizedTest
    @MethodSource("adapterForEveryProvider")
    void everyProviderWithAnAddressIsReachedOnlyThroughItsAddressCheck(String provider) {
        boolean hasNoAddress = List.of("untyped", "mock", "echo").contains(provider);

        assertThat(routing.adapterFor(provider).orElseThrow() instanceof AddressCheckedProviderAdapter).isEqualTo(!hasNoAddress);
    }

    @Test
    void theAnthropicDefaultsReachEveryAdapterThatSpeaksClaude() {
        AnthropicAdapter anthropic = (AnthropicAdapter) adapter("anthropic");
        assertThat(ReflectionTestUtils.getField(anthropic, "defaultMaxTokens")).isEqualTo(1234);
        assertThat(ReflectionTestUtils.getField(anthropic, "autoCacheSystemMinChars")).isEqualTo(77);

        assertThat(List.of("bedrock-static", "bedrock-default-chain", "bedrock-converse"))
                .allSatisfy(provider -> assertThat(((BedrockSettings) ReflectionTestUtils.getField(adapter(provider), "settings"))
                        .defaultMaxTokens()).isEqualTo(1234));
        assertThat(List.of("vertex-claude", "vertex-gemini"))
                .allSatisfy(provider -> assertThat(vertexSettings(provider).defaultMaxTokens()).isEqualTo(1234));
    }

    @Test
    void aVertexProviderServesThePublisherItNames() {
        assertThat(vertexSettings("vertex-claude").publisher()).isEqualTo(VertexPublisher.ANTHROPIC);
        assertThat(vertexSettings("vertex-gemini").publisher()).isEqualTo(VertexPublisher.GOOGLE);
    }

    @Test
    void aPresetCarriesItsProvidersRefusals() {
        var structuredOutput = new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false, null, List.of(), null,
                null, null, new ResponseFormat.JsonSchema("answer", "{\"type\":\"object\"}", true));

        assertThat(unguarded(routing.adapterFor("deepseek").orElseThrow()).invoke(structuredOutput))
                .isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> assertThat(error.httpStatus()).isEqualTo(400));
    }

    @Test
    void aProviderNamingAStoredCredentialThatCannotBeReadIsPassedOverOnEachCall() {
        ProviderAdapter stored = routing.adapterFor("stored").orElseThrow();

        assertThat(stored.invoke(chat())).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing"));
        assertThat(routing.providerProblems())
                .filteredOn(problem -> problem.provider().equals("stored"))
                .singleElement()
                .satisfies(problem -> assertThat(problem.detail())
                        .startsWith("stored credential 'team-key' (credentialsRef) cannot be read: ")
                        .contains("AETHER_CREDENTIALS_MASTER_KEY"));
    }

    @Test
    void anEchoProviderAnswersInProcess() {
        assertThat(routing.adapterFor("echo").orElseThrow().invoke(chat())).isInstanceOf(ProviderResponse.Completion.class);
    }

    private VertexSettings vertexSettings(String provider) {
        return (VertexSettings) ReflectionTestUtils.getField(adapter(provider), "settings");
    }

    private ProviderAdapter adapter(String provider) {
        return providerDefault(routing.adapterFor(provider).orElseThrow());
    }

    private static ProviderAdapter providerDefault(ProviderAdapter registered) {
        ProviderAdapter unguarded = unguarded(registered);
        return unguarded instanceof BringYourOwnKeyProviderAdapter
                ? (ProviderAdapter) ReflectionTestUtils.getField(unguarded, "providerDefault")
                : unguarded;
    }

    /** Issue #199: what the address check lets calls through to, so these tests do not depend on DNS. */
    private static ProviderAdapter unguarded(ProviderAdapter registered) {
        return registered instanceof AddressCheckedProviderAdapter checked ? checked.delegate() : registered;
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }
}
