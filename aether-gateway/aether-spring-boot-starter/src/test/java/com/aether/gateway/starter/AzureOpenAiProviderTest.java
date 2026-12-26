package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.AzureSettings;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.router.routing.CloudSettings;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.ProviderConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AzureOpenAiProviderTest {

    @TempDir
    Path home;

    private static final String REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"gpt-4o",
             "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
            """;

    private ProviderAdapterResolver adapters(Map<String, String> env) {
        return ProviderAdapters.resolver(new AetherProperties.Anthropic(4096, 0), List.of(),
                ProviderAdapterResolver.systemContext().withEnvironment(env).withUserHome(home), name -> Optional.empty());
    }

    private static ProviderConfig azure(MockWebServer server, String apiVersion, String credentials) {
        return new ProviderConfig("azure", baseUrl(server), AzureSettings.TYPE, "AZURE_OPENAI_API_KEY", CloudSettings.NONE, null,
                new AzureSettings(apiVersion, Map.of("gpt-4o", "prod-4o"), credentials, "AZURE_TENANT_ID", "AZURE_CLIENT_ID",
                        "AZURE_CLIENT_SECRET"));
    }

    private static ProviderConfig openai(MockWebServer server) {
        return new ProviderConfig("openai", baseUrl(server), "openai", "OPENAI_API_KEY");
    }

    @Test
    void anAzureProviderCallsItsDeploymentWithTheApiKeyFromTheEnvironment() throws IOException, InterruptedException {
        try (var server = new MockWebServer()) {
            server.enqueue(json(REPLY.formatted("from azure")));

            ProviderResponse response = adapters(Map.of("AZURE_OPENAI_API_KEY", "az-key"))
                    .apply(azure(server, "2024-10-21", AzureSettings.API_KEY)).invoke(chat());

            assertThat(contentOf(response)).isEqualTo("from azure");
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/openai/deployments/prod-4o/chat/completions?api-version=2024-10-21");
            assertThat(request.getHeader("api-key")).isEqualTo("az-key");
        }
    }

    @Test
    void anAzureProviderWithManagedIdentitySendsABearerToken() throws IOException, InterruptedException {
        try (var server = new MockWebServer()) {
            server.enqueue(json("{\"access_token\":\"mi-token\",\"expires_in\":3600}"));
            server.enqueue(json(REPLY.formatted("from azure")));
            Map<String, String> env = Map.of("IDENTITY_ENDPOINT", baseUrl(server) + "/msi/token", "IDENTITY_HEADER", "h");

            ProviderResponse response = adapters(env).apply(azure(server, null, AzureSettings.MANAGED_IDENTITY)).invoke(chat());

            assertThat(contentOf(response)).isEqualTo("from azure");
            server.takeRequest(5, TimeUnit.SECONDS);
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/openai/v1/chat/completions");
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer mi-token");
        }
    }

    @Test
    void aRouteFailsOverFromOpenAiToAzureOpenAi() throws IOException {
        try (var openaiServer = new MockWebServer(); var azureServer = new MockWebServer()) {
            openaiServer.setDispatcher(new okhttp3.mockwebserver.QueueDispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(503).setBody("{}");
                }
            });
            azureServer.enqueue(json(REPLY.formatted("from azure")));

            ProviderResponse response = route(Map.of("openai", openai(openaiServer), "azure", azure(azureServer, "2024-10-21",
                    AzureSettings.API_KEY)), "openai", "azure").complete(chat());

            assertThat(contentOf(response)).isEqualTo("from azure");
            assertThat(azureServer.getRequestCount()).isEqualTo(1);
        }
    }

    @Test
    void aRouteFailsOverFromAzureOpenAiToOpenAi() throws IOException {
        try (var openaiServer = new MockWebServer(); var azureServer = new MockWebServer()) {
            azureServer.setDispatcher(new okhttp3.mockwebserver.QueueDispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(429).setBody("{}");
                }
            });
            openaiServer.enqueue(json(REPLY.formatted("from openai")));

            ProviderResponse response = route(Map.of("openai", openai(openaiServer), "azure", azure(azureServer, null,
                    AzureSettings.API_KEY)), "azure", "openai").complete(chat());

            assertThat(contentOf(response)).isEqualTo("from openai");
        }
    }

    private ResilientRouter route(Map<String, ProviderConfig> providers, String first, String second) {
        ProviderAdapterResolver factory = adapters(Map.of("AZURE_OPENAI_API_KEY", "az-key", "OPENAI_API_KEY", "oa-key"));
        Map<String, ProviderAdapter> adapters = Map.of(
                first, factory.apply(providers.get(first)), second, factory.apply(providers.get(second)));
        RouteConfig route = new RouteConfig("gpt-4o", List.of(new ChainMember(first, "gpt-4o", 100), new ChainMember(second, "gpt-4o", null)));
        RoutingSource source = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return alias.equals(route.alias()) ? Optional.of(route) : Optional.empty();
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.ofNullable(adapters.get(providerName));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return Map.of(route.alias(), route);
            }
        };
        return new ResilientRouter(source, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(1, 5), 0, Duration.ofSeconds(10), null);
    }

    private static String contentOf(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return ((ProviderResponse.Completion) response).response().choices().getFirst().message().content();
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hello")), false);
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }
}
