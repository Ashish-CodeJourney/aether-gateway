package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #170: a {@link ProviderAdapterFactory} bean adds a provider type
 * to the gateway, and a request over HTTP is routed to it.
 */
@SpringBootTest(
        classes = {AetherGatewayApplication.class, CustomProviderTypeTest.FakeProviderType.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "aether.routing.config-path=src/test/resources/custom-provider-type-routing.yaml",
                "aether.cost-model.config-path=../cost-model.yaml",
                "aether.admin.api-key=custom-provider-admin-key",
        })
@ActiveProfiles("lite")
class CustomProviderTypeTest {

    private static final Pattern RAW_KEY = Pattern.compile("\"raw_key\"\\s*:\\s*\"([^\"]+)\"");

    private record FakeAdapter(String providerName, String reply) implements ProviderAdapter {

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return new ProviderResponse.Completion(new ChatCompletionResponse("fake-1", "chat.completion", 1L, request.model(),
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", reply), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeProviderType {

        @Bean
        ProviderAdapterContext hermeticEnvironment() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of("FAKE_TEST_KEY", "sk-from-the-test"));
        }

        @Bean
        @Order(2)
        ProviderAdapterFactory askedSecond() {
            return (provider, context) -> "fake-test".equals(provider.type())
                    ? Optional.of(new FakeAdapter(provider.name(), "from the second factory"))
                    : Optional.empty();
        }

        @Bean
        @Order(1)
        ProviderAdapterFactory askedFirst() {
            return (provider, context) -> "fake-test".equals(provider.type())
                    ? Optional.of(new FakeAdapter(provider.name(), "fake-test answered with key " + context.apiKey()))
                    : Optional.empty();
        }
    }

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void aRequestIsRoutedToTheProviderTypeAFactoryBeanAdds() throws Exception {
        HttpResponse<String> response = chat("fake");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Aether-Provider")).contains("fake");
        assertThat(response.body()).contains("fake-test answered with key sk-from-the-test");
    }

    @Test
    void builtInTypesStillWorkNextToACustomFactory() throws Exception {
        HttpResponse<String> response = chat("echo");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Echo: hello");
    }

    private HttpResponse<String> chat(String model) throws Exception {
        return send("/v1/chat/completions", "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}",
                "Authorization", "Bearer " + newApiKey());
    }

    private String newApiKey() throws Exception {
        HttpResponse<String> created = send("/admin/api-keys", "{\"name\":\"custom-provider\",\"tags\":[]}",
                "X-Aether-Admin-Key", "custom-provider-admin-key");
        assertThat(created.statusCode()).isEqualTo(201);
        Matcher matcher = RAW_KEY.matcher(created.body());
        assertThat(matcher.find()).as("raw_key in %s", created.body()).isTrue();
        return matcher.group(1);
    }

    private HttpResponse<String> send(String path, String body, String headerName, String headerValue) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header(headerName, headerValue)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
