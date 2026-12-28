package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import com.aether.gateway.router.credentials.StoredCredentialProviderAdapter;
import com.aether.gateway.router.routing.CloudSettings;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.ProviderConfig;
import com.aether.gateway.router.routing.RoutingYamlParser;
import com.aether.gateway.router.routing.SsrfProtectionException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #170: pins which adapter the starter builds for every provider
 * type in routing.yaml, and where each one's credential comes from, so
 * the wiring can move without changing what a routing file means. The
 * one deliberate change since: an unrecognised type used to be built as
 * the mock adapter and is now refused.
 */
class ProviderAdapterWiringCharacterisationTest {

    private static final String EVERY_TYPE = """
            providers:
              untyped:
                baseUrl: https://8.8.8.8
              mock:
                type: mock
                baseUrl: https://8.8.8.8
              echo:
                type: echo
              ollama:
                type: ollama
                baseUrl: https://8.8.8.8
              gemini:
                type: gemini
                baseUrl: https://8.8.8.8
              anthropic:
                type: anthropic
                baseUrl: https://8.8.8.8
              openai:
                type: openai
                baseUrl: https://8.8.8.8
              openai-compatible:
                type: openai-compatible
                baseUrl: https://8.8.8.8
              gemini-at-its-own-endpoint:
                type: gemini
              anthropic-at-its-own-endpoint:
                type: anthropic
              openai-at-its-own-endpoint:
                type: openai
              azure-api-key:
                type: azure-openai
                endpoint: https://8.8.8.8
              azure-managed-identity:
                type: azure-openai
                endpoint: https://8.8.8.8
                credentials: managed-identity
              azure-client-secret:
                type: azure-openai
                endpoint: https://8.8.8.8
                credentials: client-secret
              bedrock-static:
                type: bedrock
                region: us-east-1
                baseUrl: https://8.8.8.8
              bedrock-default-chain:
                type: bedrock
                region: us-east-1
                credentials: default
                baseUrl: https://8.8.8.8
              bedrock-converse:
                type: bedrock-converse
                region: us-east-1
                baseUrl: https://8.8.8.8
              vertex-claude:
                type: vertex
                region: us-central1
                project: p1
                credentials: default
                baseUrl: https://8.8.8.8
              vertex-static:
                type: vertex
                region: us-central1
                project: p1
                baseUrl: https://8.8.8.8
              vertex-gemini:
                type: vertex
                region: us-central1
                project: p1
                publisher: google
                credentials: default
                baseUrl: https://8.8.8.8
              openrouter:
                type: openrouter
              mistral:
                type: mistral
              deepseek:
                type: deepseek
              xai:
                type: xai
              together:
                type: together
              groq:
                type: groq
              cohere:
                type: cohere
              stored:
                type: openai
                baseUrl: https://8.8.8.8
                credentialsRef: team-key
            routes: []
            """;

    @TempDir
    Path home;

    private Function<ProviderConfig, ProviderAdapter> wiring(Map<String, String> env) {
        return wiring(env, name -> Optional.empty());
    }

    private Function<ProviderConfig, ProviderAdapter> wiring(Map<String, String> env, Function<String, Optional<String>> storedCredentials) {
        return wiring(new AetherProperties.Anthropic(1234, 0), env, storedCredentials);
    }

    private Function<ProviderConfig, ProviderAdapter> wiring(AetherProperties.Anthropic anthropic, Map<String, String> env,
                                                             Function<String, Optional<String>> storedCredentials) {
        return ProviderAdapters.resolver(anthropic, List.of(),
                ProviderAdapterResolver.systemContext().withEnvironment(env).withUserHome(home), storedCredentials);
    }

    private static final boolean NEEDS_CREDENTIALS = true;
    private static final boolean CALLED_WITHOUT = false;

    /** Every variable a provider in {@link #EVERY_TYPE} names, itself or by its type's default. */
    private static final Map<String, String> EVERY_VARIABLE_SET = Map.ofEntries(
            Map.entry("AZURE_OPENAI_API_KEY", "k"), Map.entry("AZURE_TENANT_ID", "t"), Map.entry("AZURE_CLIENT_ID", "c"),
            Map.entry("AZURE_CLIENT_SECRET", "s"), Map.entry("AWS_ACCESS_KEY_ID", "AKID"), Map.entry("AWS_SECRET_ACCESS_KEY", "s"),
            Map.entry("OPENROUTER_API_KEY", "k"), Map.entry("MISTRAL_API_KEY", "k"), Map.entry("DEEPSEEK_API_KEY", "k"),
            Map.entry("XAI_API_KEY", "k"), Map.entry("TOGETHER_API_KEY", "k"), Map.entry("GROQ_API_KEY", "k"),
            Map.entry("COHERE_API_KEY", "k"), Map.entry("OPENAI_API_KEY", "k"), Map.entry("ANTHROPIC_API_KEY", "k"),
            Map.entry("GEMINI_API_KEY", "k"));

    /**
     * The adapter each provider gets when its credentials are present,
     * and whether it is replaced by {@link CredentialsMissingProviderAdapter}
     * when no variable is set (issue #198). {@code vertex-static} names
     * no service account, so it has no credentials in either case.
     */
    static Stream<Arguments> adapterForEveryProvider() {
        return Stream.of(
                Arguments.of("untyped", MockProviderAdapter.class, CALLED_WITHOUT),
                Arguments.of("mock", MockProviderAdapter.class, CALLED_WITHOUT),
                Arguments.of("echo", EchoProviderAdapter.class, CALLED_WITHOUT),
                Arguments.of("ollama", OllamaAdapter.class, CALLED_WITHOUT),
                Arguments.of("gemini", GeminiAdapter.class, CALLED_WITHOUT),
                Arguments.of("anthropic", AnthropicAdapter.class, CALLED_WITHOUT),
                Arguments.of("openai", OpenAiCompatibleAdapter.class, CALLED_WITHOUT),
                Arguments.of("openai-compatible", OpenAiCompatibleAdapter.class, CALLED_WITHOUT),
                Arguments.of("gemini-at-its-own-endpoint", GeminiAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("anthropic-at-its-own-endpoint", AnthropicAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("openai-at-its-own-endpoint", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("azure-api-key", AzureOpenAiAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("azure-managed-identity", AzureOpenAiAdapter.class, CALLED_WITHOUT),
                Arguments.of("azure-client-secret", AzureOpenAiAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("bedrock-static", BedrockAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("bedrock-default-chain", BedrockAdapter.class, CALLED_WITHOUT),
                Arguments.of("bedrock-converse", BedrockConverseAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("vertex-claude", VertexAdapter.class, CALLED_WITHOUT),
                Arguments.of("vertex-static", CredentialsMissingProviderAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("vertex-gemini", VertexAdapter.class, CALLED_WITHOUT),
                Arguments.of("openrouter", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("mistral", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("deepseek", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("xai", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("together", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("groq", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("cohere", OpenAiCompatibleAdapter.class, NEEDS_CREDENTIALS),
                Arguments.of("stored", StoredCredentialProviderAdapter.class, CALLED_WITHOUT));
    }

    @ParameterizedTest
    @MethodSource("adapterForEveryProvider")
    void everyProviderInARoutingFileGetsTheAdapterOfItsType(String provider, Class<? extends ProviderAdapter> adapterType) {
        ProviderConfig config = new RoutingYamlParser().parse(EVERY_TYPE).providers().get(provider);

        ProviderAdapter adapter = wiring(EVERY_VARIABLE_SET).apply(config);

        assertThat(adapter).isExactlyInstanceOf(adapterType);
        assertThat(adapter.providerName()).isEqualTo(provider);
    }

    @Test
    void theProvidersReplacedWhenNoVariableIsSetAreTheOnesTheGatewayReplaces() {
        assertThat(adapterForEveryProvider().filter(row -> (boolean) row.get()[2]).map(row -> (String) row.get()[0]))
                .containsExactlyInAnyOrder("azure-api-key", "azure-client-secret", "bedrock-static", "bedrock-converse", "vertex-static",
                        "gemini-at-its-own-endpoint", "anthropic-at-its-own-endpoint", "openai-at-its-own-endpoint",
                        "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere");
    }

    @ParameterizedTest
    @MethodSource("adapterForEveryProvider")
    void aProviderWhoseCredentialVariablesAreUnsetIsReplacedByOneThatNeverCallsUpstream(
            String provider, Class<? extends ProviderAdapter> adapterType, boolean needsCredentials) {
        ProviderConfig config = new RoutingYamlParser().parse(EVERY_TYPE).providers().get(provider);

        ProviderAdapter adapter = wiring(Map.of()).apply(config);

        assertThat(adapter).isExactlyInstanceOf(needsCredentials ? CredentialsMissingProviderAdapter.class : adapterType);
        assertThat(adapter.providerName()).isEqualTo(provider);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "gemini-at-its-own-endpoint,    https://generativelanguage.googleapis.com",
            "anthropic-at-its-own-endpoint, https://api.anthropic.com/v1",
            "openai-at-its-own-endpoint,    https://api.openai.com/v1",
            "groq,                          https://api.groq.com/openai/v1"})
    void aHostedProviderThatNamesNoBaseUrlIsBuiltForItsVendorsEndpoint(String provider, String endpoint) {
        ProviderConfig config = new RoutingYamlParser().parse(EVERY_TYPE).providers().get(provider);

        assertThat(config.baseUrl()).isEqualTo(endpoint);
        assertThat(wiring(Map.of()).apply(config).providerName()).isEqualTo(provider);
    }

    @Test
    void theCharacterisedRoutingFileCoversEveryProviderItDeclares() {
        assertThat(new RoutingYamlParser().parse(EVERY_TYPE).providers().keySet())
                .containsExactlyInAnyOrderElementsOf(adapterForEveryProvider().map(row -> (String) row.get()[0]).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "openai-compatible", "ollama"})
    void aBearerKeyProviderSendsTheKeyNamedByItsEnvironmentVariable(String type) throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(OPENAI_REPLY));

            wiring(Map.of("MY_KEY", "secret")).apply(new ProviderConfig("p", baseUrl(server), type, "MY_KEY")).invoke(chat());

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).isEqualTo("Bearer secret");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "openai-compatible", "ollama", "groq", "gemini", "anthropic"})
    void aProviderIsNotCalledWhenTheKeyVariableItNamesIsUnsetOrBlank(String type) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            ProviderConfig config = new ProviderConfig("p", baseUrl(server), type, "MY_KEY");

            ProviderResponse unset = wiring(Map.of()).apply(config).invoke(chat());
            ProviderResponse blank = wiring(Map.of("MY_KEY", "  ")).apply(config).invoke(chat());

            assertThat(List.of(unset, blank)).allSatisfy(response -> assertThat(response)
                    .isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
                        assertThat(error.httpStatus()).isEqualTo(401);
                        assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
                    }));
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "openai-compatible", "ollama"})
    void aBearerKeyProviderThatNamesNoKeyVariableIsCalledWithNoAuthorization(String type) throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(OPENAI_REPLY));

            wiring(Map.of()).apply(new ProviderConfig("p", baseUrl(server), type, null)).invoke(chat());

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).isNull();
        }
    }

    @Test
    void anAnthropicProviderSendsItsKeyAndTheConfiguredDefaultMaxTokens() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(CLAUDE_REPLY));

            wiring(Map.of("MY_KEY", "secret")).apply(new ProviderConfig("p", baseUrl(server), "anthropic", "MY_KEY")).invoke(chat());

            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/messages");
            assertThat(request.getHeader("x-api-key")).isEqualTo("secret");
            assertThat(request.getBody().readUtf8()).contains("\"max_tokens\":1234");
        }
    }

    @Test
    void anAnthropicProviderMarksALongSystemPromptForCachingWhenConfiguredTo() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(CLAUDE_REPLY));
            var cachingFromTenChars = wiring(new AetherProperties.Anthropic(1234, 10), Map.of(), name -> Optional.empty());
            var request = new ChatCompletionRequest("m1",
                    List.of(new ChatMessage("system", "a system prompt well past ten characters"), new ChatMessage("user", "hello")), false);

            cachingFromTenChars.apply(new ProviderConfig("p", baseUrl(server), "anthropic", null)).invoke(request);

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8()).contains("cache_control");
        }
    }

    @Test
    void aGeminiProviderSendsItsKeyAsAQueryParameter() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(GEMINI_REPLY));

            wiring(Map.of("MY_KEY", "secret")).apply(new ProviderConfig("p", baseUrl(server), "gemini", "MY_KEY")).invoke(chat());

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getRequestUrl().queryParameter("key")).isEqualTo("secret");
        }
    }

    @Test
    void aGeminiProviderThatNamesNoKeyVariableIsCalledWithNoKeyParameter() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(GEMINI_REPLY));

            wiring(Map.of()).apply(new ProviderConfig("p", baseUrl(server), "gemini", null)).invoke(chat());

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getRequestUrl().queryParameterNames()).doesNotContain("key");
        }
    }

    @Test
    void aMockProviderCallsTheMockWireFormatAndNeverSendsAKey() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(OPENAI_REPLY));

            ProviderResponse response = wiring(Map.of("MY_KEY", "secret"))
                    .apply(new ProviderConfig("p", baseUrl(server), "mock", "MY_KEY")).invoke(chat());

            assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/v1/chat/completions");
            assertThat(request.getHeader("Authorization")).isNull();
        }
    }

    @Test
    void anUnrecognisedTypeIsRefusedInsteadOfBeingBuiltAsTheMockAdapter() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            assertThatThrownBy(() -> wiring(Map.of()).apply(new ProviderConfig("p", baseUrl(server), "no-such-type", null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Provider 'p' has unknown type 'no-such-type'")
                    .hasMessageContaining("openai-compatible");
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test
    void anEchoProviderAnswersInProcess() {
        ProviderResponse response = wiring(Map.of()).apply(new ProviderConfig("p", null, "echo", null)).invoke(chat());

        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
    }

    @Test
    void aBedrockProviderWithoutStaticCredentialsLoadsAndIsPassedOverOnEachCall() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            ProviderAdapter adapter = wiring(Map.of("MY_KEY_ID", "AKID")).apply(new ProviderConfig("p", baseUrl(server), "bedrock", null,
                    new CloudSettings("us-east-1", null, "MY_KEY_ID", "MY_SECRET", "MY_TOKEN", null, null, "static")));

            assertThat(adapter.invoke(chat())).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing"));
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test
    void aVertexProviderWithoutAServiceAccountLoadsAndIsPassedOverOnEachCall() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            ProviderAdapter adapter = wiring(Map.of()).apply(vertexWithServiceAccountFrom(server, "MY_SERVICE_ACCOUNT"));

            assertThat(adapter.invoke(chat())).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing"));
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test
    void aVertexServiceAccountWhoseTokenHostIsNotTrustedIsRefusedWhenTheProviderIsBuilt() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            Map<String, String> env = Map.of("MY_SERVICE_ACCOUNT", serviceAccountJson("https://tokens.example.com/token"));

            assertThatThrownBy(() -> wiring(env).apply(vertexWithServiceAccountFrom(server, "MY_SERVICE_ACCOUNT")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("tokens.example.com")
                    .hasMessageContaining("AETHER_VERTEX_TOKEN_HOSTS");
        }
    }

    @Test
    void aTrustedVertexTokenHostStillHasToPassThePrivateAddressCheck() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            Map<String, String> env = Map.of(
                    "MY_SERVICE_ACCOUNT", serviceAccountJson("https://127.0.0.1/token"),
                    "AETHER_VERTEX_TOKEN_HOSTS", "127.0.0.1");

            assertThatThrownBy(() -> wiring(env).apply(vertexWithServiceAccountFrom(server, "MY_SERVICE_ACCOUNT")))
                    .isInstanceOf(SsrfProtectionException.class)
                    .hasMessageContaining("vertex token endpoint");
        }
    }

    @Test
    void anAzureClientSecretTokenEndpointHasToPassThePrivateAddressCheck() {
        Map<String, String> env = Map.of(
                "AZURE_TENANT_ID", "tenant", "AZURE_CLIENT_ID", "client", "AZURE_CLIENT_SECRET", "secret",
                "AZURE_AUTHORITY_HOST", "https://127.0.0.1", "AETHER_AZURE_TOKEN_HOSTS", "127.0.0.1");
        ProviderConfig config = new RoutingYamlParser().parse(EVERY_TYPE).providers().get("azure-client-secret");

        assertThatThrownBy(() -> wiring(env).apply(config))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("azure-client-secret token endpoint");
    }

    private static ProviderConfig vertexWithServiceAccountFrom(MockWebServer server, String serviceAccountEnvVar) {
        return new ProviderConfig("p", baseUrl(server), "vertex", null,
                new CloudSettings("us-central1", "p1", null, null, null, serviceAccountEnvVar, "anthropic", "static"));
    }

    private static String serviceAccountJson(String tokenUri) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            String privateKey = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
            return "{\"client_email\":\"sa@p1.iam.gserviceaccount.com\",\"private_key\":\"-----BEGIN PRIVATE KEY-----"
                    + privateKey + "-----END PRIVATE KEY-----\",\"token_uri\":\"" + tokenUri + "\"}";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static final String OPENAI_REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m1",
             "choices":[{"index":0,"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
            """;

    private static final String CLAUDE_REPLY = """
            {"id":"msg_1","type":"message","role":"assistant","model":"m1",
             "content":[{"type":"text","text":"hello"}],
             "stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":3}}
            """;

    private static final String GEMINI_REPLY = """
            {"candidates":[{"content":{"parts":[{"text":"hello"}],"role":"model"},"finishReason":"STOP","index":0}],
             "usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":2,"totalTokenCount":7}}
            """;
}
