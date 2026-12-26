package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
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
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class BuiltInProviderAdaptersTest {

    private record CloudFixture(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher, boolean usesDefaultChain,
                         String batchStorageUri, String batchRoleArn, String batchBucket) implements ProviderDefinition.Cloud {

        static final CloudFixture NONE = new CloudFixture(null, null, null, null, null, null, null, false, null, null, null);
        static final CloudFixture AWS = new CloudFixture("us-east-1", null, "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN",
                null, null, false, null, null, null);
        static final CloudFixture GOOGLE = new CloudFixture("us-central1", "p1", null, null, null, null, "anthropic", false, null, null, null);
    }

    private record AzureFixture(String apiVersion, Map<String, String> deployments, String credentials, String tenantIdEnvVar,
                         String clientIdEnvVar, String clientSecretEnvVar) implements ProviderDefinition.Azure {

        static final AzureFixture NONE = new AzureFixture(null, Map.of(), null, null, null, null);
        static final AzureFixture API_KEY = new AzureFixture(null, Map.of(), "api-key", "AZURE_TENANT_ID", "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET");
    }

    private record Provider(String name, String type, String baseUrl, String apiKeyEnvVar, String credentialsRef,
                            CloudFixture cloud, AzureFixture azure) implements ProviderDefinition {

        static Provider ofType(String type) {
            return new Provider("p", type, "https://8.8.8.8", null, null, cloudFor(type), "azure-openai".equals(type) ? AzureFixture.API_KEY : AzureFixture.NONE);
        }

        private static CloudFixture cloudFor(String type) {
            return switch (type) {
                case "bedrock", "bedrock-converse" -> CloudFixture.AWS;
                case "vertex" -> CloudFixture.GOOGLE;
                default -> CloudFixture.NONE;
            };
        }

        Provider at(String url) {
            return new Provider(name, type, url, apiKeyEnvVar, credentialsRef, cloud, azure);
        }
    }

    private static final ProviderAdapterContext CONTEXT =
            new ProviderAdapterContext(Map.of(), Path.of("/nonexistent-home"), Clock.systemUTC(), (description, url) -> { });

    private final BuiltInProviderAdapters builtIn = new BuiltInProviderAdapters(new BuiltInProviderAdapters.Settings(4096, 0));

    static Stream<Arguments> adapterForEveryBuiltInType() {
        return Stream.of(
                Arguments.of("mock", MockProviderAdapter.class),
                Arguments.of("echo", EchoProviderAdapter.class),
                Arguments.of("ollama", OllamaAdapter.class),
                Arguments.of("gemini", GeminiAdapter.class),
                Arguments.of("anthropic", AnthropicAdapter.class),
                Arguments.of("openai", OpenAiCompatibleAdapter.class),
                Arguments.of("openai-compatible", OpenAiCompatibleAdapter.class),
                Arguments.of("azure-openai", AzureOpenAiAdapter.class),
                Arguments.of("bedrock", BedrockAdapter.class),
                Arguments.of("bedrock-converse", BedrockConverseAdapter.class),
                Arguments.of("vertex", VertexAdapter.class),
                Arguments.of("openrouter", OpenAiCompatibleAdapter.class),
                Arguments.of("mistral", OpenAiCompatibleAdapter.class),
                Arguments.of("deepseek", OpenAiCompatibleAdapter.class),
                Arguments.of("xai", OpenAiCompatibleAdapter.class),
                Arguments.of("together", OpenAiCompatibleAdapter.class),
                Arguments.of("groq", OpenAiCompatibleAdapter.class),
                Arguments.of("cohere", OpenAiCompatibleAdapter.class));
    }

    @ParameterizedTest
    @MethodSource("adapterForEveryBuiltInType")
    void buildsTheAdapterOfEveryBuiltInType(String type, Class<? extends ProviderAdapter> adapterType) {
        Optional<ProviderAdapter> adapter = builtIn.create(Provider.ofType(type), CONTEXT);

        assertThat(adapter).hasValueSatisfying(built -> {
            assertThat(built).isExactlyInstanceOf(adapterType);
            assertThat(built.providerName()).isEqualTo("p");
        });
    }

    @Test
    void theBuiltInTypeNamesAreExactlyTheTypesItBuilds() {
        assertThat(BuiltInProviderTypes.ALL)
                .containsExactlyInAnyOrderElementsOf(adapterForEveryBuiltInType().map(row -> (String) row.get()[0]).toList());
    }

    @Test
    void declinesATypeItDoesNotKnow() {
        assertThat(builtIn.create(Provider.ofType("no-such-type"), CONTEXT)).isEmpty();
    }

    @Test
    void callsUpstreamWithTheApiKeyTheContextCarries() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""
                    {"id":"c1","object":"chat.completion","created":1,"model":"m1",
                     "choices":[{"index":0,"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
                    """));
            String url = server.url("/").toString();

            builtIn.create(Provider.ofType("openai").at(url.substring(0, url.length() - 1)), CONTEXT.withApiKey("sk-from-context"))
                    .orElseThrow()
                    .invoke(new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false));

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).isEqualTo("Bearer sk-from-context");
        }
    }
}
