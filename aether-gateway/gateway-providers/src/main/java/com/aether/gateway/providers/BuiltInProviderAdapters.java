package com.aether.gateway.providers;

import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureAuthSettings;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockBatchSettings;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.cloudauth.AwsDefaultCredentialChain;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.vertex.AccessTokens;
import com.aether.gateway.providers.vertex.GoogleApplicationDefaultCredentials;
import com.aether.gateway.providers.vertex.ServiceAccountKey;
import com.aether.gateway.providers.vertex.ServiceAccountTokenSource;
import com.aether.gateway.providers.vertex.TokenEndpointPolicy;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;

import java.util.Optional;

/**
 * The one place that maps a routing.yaml provider
 * {@code type} to its adapter, shared by the gateway and the Spring Boot
 * starter. Every credential is read through the
 * {@link ProviderAdapterContext} - never from the process environment
 * directly - and is never logged or handed to anything that serialises
 * configuration back out.
 *
 * <p>Every HTTP client an adapter uses, including the ones that fetch
 * cloud credentials and tokens, comes from {@link UpstreamHttp} with the
 * limits the context carries, so no built-in adapter can wait on a
 * silent provider for ever.
 */
public final class BuiltInProviderAdapters implements ProviderAdapterFactory {

    /**
     * {@code defaultMaxTokens} applies to every adapter that speaks
     * Claude's Messages format (Anthropic, Bedrock, Vertex): that API
     * requires max_tokens and a request need not carry one.
     */
    public record Settings(int defaultMaxTokens, int anthropicAutoCacheSystemMinChars) {
    }

    private final Settings settings;

    public BuiltInProviderAdapters(Settings settings) {
        this.settings = settings;
    }

    @Override
    public Optional<ProviderAdapter> create(ProviderDefinition provider, ProviderAdapterContext context) {
        return BuiltInProviderTypes.contains(provider.type()) ? Optional.of(adapter(provider, context)) : Optional.empty();
    }

    private ProviderAdapter adapter(ProviderDefinition provider, ProviderAdapterContext context) {
        String apiKey = context.apiKey();
        UpstreamHttp http = UpstreamHttp.of(context.timeouts());
        return switch (provider.type()) {
            case "echo" -> new EchoProviderAdapter(provider.name());
            case "ollama" -> new OllamaAdapter(provider.name(), provider.baseUrl(), apiKey, http.rest(), http.web());
            case "gemini" -> new GeminiAdapter(provider.name(), provider.baseUrl(), apiKey, http.rest(), http.web());
            case "anthropic" -> new AnthropicAdapter(provider.name(), provider.baseUrl(), apiKey, settings.defaultMaxTokens(),
                    settings.anthropicAutoCacheSystemMinChars(), http.rest(), http.web());
            case "bedrock" -> new BedrockAdapter(bedrockSettings(provider, context, http), context.clock(),
                    http.rest(), http.web());
            case "bedrock-converse" -> new BedrockConverseAdapter(bedrockSettings(provider, context, http), context.clock(),
                    http.rest(), http.web());
            case "vertex" -> new VertexAdapter(
                    new VertexSettings(provider.name(), provider.baseUrl(), provider.cloud().project(), provider.cloud().region(),
                            settings.defaultMaxTokens(), VertexPublisher.fromName(provider.cloud().publisher()),
                            provider.cloud().batchBucket(), null),
                    vertexTokens(provider.cloud(), context, http), http.rest(), http.web());
            // OpenAI's own wire format, which LiteLLM, vLLM and anything
            // else fronting an OpenAI-compatible endpoint speak too. Only
            // "openai" applies what is known of OpenAI's models: another
            // server's may have similar names. Named presets
            // (issue #117) add each provider's documented limits.
            case "openai" -> new OpenAiCompatibleAdapter(
                    provider.name(), provider.baseUrl(), apiKey, OpenAiCompatiblePreset.OPENAI, http.rest(), http.web());
            case "openai-compatible" -> new OpenAiCompatibleAdapter(
                    provider.name(), provider.baseUrl(), apiKey, http.rest(), http.web());
            case "azure-openai" -> azureOpenAi(provider, context, http);
            case "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere" -> new OpenAiCompatibleAdapter(
                    provider.name(), provider.baseUrl(), apiKey, OpenAiCompatiblePreset.forType(provider.type()),
                    http.rest(), http.web());
            default -> new MockProviderAdapter(provider.name(), provider.baseUrl(), http.rest(), http.web());
        };
    }

    private BedrockSettings bedrockSettings(ProviderDefinition provider, ProviderAdapterContext context, UpstreamHttp http) {
        ProviderDefinition.Cloud cloud = provider.cloud();
        return new BedrockSettings(provider.name(), provider.baseUrl(), cloud.region(), awsCredentialsProvider(cloud, context, http),
                settings.defaultMaxTokens(), new BedrockBatchSettings(cloud.batchStorageUri(), cloud.batchRoleArn()));
    }

    private static AwsCredentialsProvider awsCredentialsProvider(ProviderDefinition.Cloud cloud, ProviderAdapterContext context,
                                                                 UpstreamHttp http) {
        return cloud.usesDefaultChain()
                ? AwsDefaultCredentialChain.standard(context.environment(), context.userHome(), context.clock(), http.rest())
                : AwsCredentialsProvider.fixed(staticAwsCredentials(cloud, context));
    }

    private static AwsCredentials staticAwsCredentials(ProviderDefinition.Cloud cloud, ProviderAdapterContext context) {
        Optional<String> accessKeyId = context.environmentVariable(cloud.awsAccessKeyIdEnvVar());
        Optional<String> secretAccessKey = context.environmentVariable(cloud.awsSecretAccessKeyEnvVar());
        if (accessKeyId.isEmpty() || secretAccessKey.isEmpty()) {
            return null;
        }
        return new AwsCredentials(accessKeyId.get(), secretAccessKey.get(),
                context.environmentVariable(cloud.awsSessionTokenEnvVar()).orElse(null));
    }

    private static AccessTokens vertexTokens(ProviderDefinition.Cloud cloud, ProviderAdapterContext context, UpstreamHttp http) {
        TokenEndpointPolicy tokenHosts = TokenEndpointPolicy.fromSetting(context.environment().get(TokenEndpointPolicy.SETTING));
        if (cloud.usesDefaultChain()) {
            return GoogleApplicationDefaultCredentials.standard(context.environment(), context.userHome(), tokenHosts, context.clock(),
                    http.rest());
        }
        Optional<String> serviceAccount = context.environmentVariable(cloud.serviceAccountEnvVar());
        if (serviceAccount.isEmpty()) {
            return null;
        }
        ServiceAccountKey key = ServiceAccountKey.fromEnvValue(serviceAccount.get());
        tokenHosts.check(key.tokenUri());
        context.endpoints().validate("vertex token endpoint", key.tokenUri());
        return new ServiceAccountTokenSource(key, context.clock(), http.rest());
    }

    private static ProviderAdapter azureOpenAi(ProviderDefinition provider, ProviderAdapterContext context, UpstreamHttp http) {
        ProviderDefinition.Azure azure = provider.azure();
        return AzureOpenAiAdapter.create(provider.name(), provider.baseUrl(), azure.apiVersion(), azure.deployments(),
                new AzureAuthSettings(azure.credentials(), azure.tenantIdEnvVar(), azure.clientIdEnvVar(), azure.clientSecretEnvVar()),
                context.apiKey(), context.environment(),
                url -> context.endpoints().validate(provider.name() + " token endpoint", url), http.rest(), http.rest(), http.web());
    }
}
