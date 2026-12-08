package com.aether.gateway.starter;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.cloudauth.AwsDefaultCredentialChain;
import com.aether.gateway.providers.vertex.AccessTokens;
import com.aether.gateway.providers.vertex.GoogleApplicationDefaultCredentials;
import com.aether.gateway.providers.vertex.ServiceAccountKey;
import com.aether.gateway.providers.vertex.ServiceAccountTokenSource;
import com.aether.gateway.providers.vertex.TokenEndpointPolicy;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexSettings;
import com.aether.gateway.router.routing.CloudSettings;
import com.aether.gateway.router.routing.ProviderBaseUrlValidator;
import com.aether.gateway.router.routing.ProviderConfig;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.nio.file.Path;
import java.time.Clock;
import java.util.function.Function;

record ProviderAdapters(AetherProperties.Anthropic anthropic) implements Function<ProviderConfig, ProviderAdapter> {

    @Override
    public ProviderAdapter apply(ProviderConfig config) {
        String apiKey = envOrNull(config.apiKeyEnvVar());
        return switch (config.type()) {
            case "echo" -> new EchoProviderAdapter(config.name());
            case "ollama" -> new OllamaAdapter(config.name(), config.baseUrl(), apiKey, RestClient.builder(), WebClient.builder());
            case "gemini" -> new GeminiAdapter(config.name(), config.baseUrl(), apiKey, RestClient.builder(), WebClient.builder());
            case "anthropic" -> new AnthropicAdapter(config.name(), config.baseUrl(), apiKey, anthropic.defaultMaxTokens(),
                    anthropic.autoCacheSystemMinChars(), RestClient.builder(), WebClient.builder());
            case "bedrock" -> new BedrockAdapter(
                    new BedrockSettings(config.name(), config.baseUrl(), config.cloud().region(),
                            awsCredentialsProvider(config.cloud()), anthropic.defaultMaxTokens()),
                    Clock.systemUTC(), RestClient.builder(), WebClient.builder());
            case "vertex" -> new VertexAdapter(
                    new VertexSettings(config.name(), config.baseUrl(), config.cloud().project(), config.cloud().region(),
                            anthropic.defaultMaxTokens()),
                    vertexTokens(config.cloud()), RestClient.builder(), WebClient.builder());
            case "groq", "openai", "openai-compatible" -> new OpenAiCompatibleAdapter(
                    config.name(), config.baseUrl(), apiKey, RestClient.builder(), WebClient.builder());
            default -> new MockProviderAdapter(config.name(), config.baseUrl(), RestClient.builder(), WebClient.builder());
        };
    }

    private static AwsCredentialsProvider awsCredentialsProvider(CloudSettings cloud) {
        return cloud.usesDefaultChain()
                ? AwsDefaultCredentialChain.standard(System.getenv(), Path.of(System.getProperty("user.home")), Clock.systemUTC())
                : AwsCredentialsProvider.fixed(awsCredentials(cloud));
    }

    private static AwsCredentials awsCredentials(CloudSettings cloud) {
        String accessKeyId = envOrNull(cloud.awsAccessKeyIdEnvVar());
        String secretAccessKey = envOrNull(cloud.awsSecretAccessKeyEnvVar());
        if (accessKeyId == null || secretAccessKey == null) {
            return null;
        }
        return new AwsCredentials(accessKeyId, secretAccessKey, envOrNull(cloud.awsSessionTokenEnvVar()));
    }

    private static AccessTokens vertexTokens(CloudSettings cloud) {
        if (cloud.usesDefaultChain()) {
            return GoogleApplicationDefaultCredentials.standard(System.getenv(), Path.of(System.getProperty("user.home")),
                    TokenEndpointPolicy.fromSetting(System.getenv(TokenEndpointPolicy.SETTING)), Clock.systemUTC());
        }
        String serviceAccount = envOrNull(cloud.serviceAccountEnvVar());
        if (serviceAccount == null) {
            return null;
        }
        ServiceAccountKey key = ServiceAccountKey.fromEnvValue(serviceAccount);
        TokenEndpointPolicy.fromSetting(System.getenv(TokenEndpointPolicy.SETTING)).check(key.tokenUri());
        new ProviderBaseUrlValidator().validate("vertex token endpoint", key.tokenUri());
        return new ServiceAccountTokenSource(key, Clock.systemUTC(), RestClient.builder());
    }

    private static String envOrNull(String envVarName) {
        String value = envVarName == null ? null : System.getenv(envVarName);
        return value == null || value.isBlank() ? null : value;
    }
}
