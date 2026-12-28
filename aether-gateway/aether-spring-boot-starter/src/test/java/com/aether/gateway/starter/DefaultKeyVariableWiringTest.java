package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.ProviderConfig;
import com.aether.gateway.router.routing.RoutingYamlParser;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What leaves for the provider when only the conventional key variable is
 * set: the key at the type's default base URL, and no trace of it at a
 * base URL the operator typed.
 */
class DefaultKeyVariableWiringTest {

    private static final String SECRET = "sk-only-in-the-environment";

    private static final String TYPES = """
            openai,     OPENAI_API_KEY
            anthropic,  ANTHROPIC_API_KEY
            gemini,     GEMINI_API_KEY
            openrouter, OPENROUTER_API_KEY
            mistral,    MISTRAL_API_KEY
            deepseek,   DEEPSEEK_API_KEY
            xai,        XAI_API_KEY
            together,   TOGETHER_API_KEY
            groq,       GROQ_API_KEY
            cohere,     COHERE_API_KEY
            """;

    private static final Map<String, String> EVERY_DEFAULT_VARIABLE_SET = Stream.of(TYPES.strip().split("\n"))
            .collect(Collectors.toMap(row -> row.split(",")[1].strip(), row -> SECRET));

    @TempDir
    Path home;

    @ParameterizedTest
    @CsvSource(textBlock = TYPES)
    void noKeyLeavesForABaseUrlTheOperatorTyped(String type, String variable) throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(401));
            ProviderConfig typed = parsed("type: " + type + "\nbaseUrl: " + baseUrl(server));
            ProviderAdapterResolver wiring = wiring(EVERY_DEFAULT_VARIABLE_SET);

            wiring.apply(typed).invoke(chat());

            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getHeader("Authorization")).isNull();
            assertThat(request.getHeader("x-api-key")).isNull();
            assertThat(request.getHeader("api-key")).isNull();
            assertThat(request.getHeaders().toMultimap().toString()).doesNotContain(SECRET);
            assertThat(request.getPath()).doesNotContain(SECRET);
            assertThat(wiring(Map.of()).missingCredentials(typed)).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource(textBlock = TYPES)
    void atTheDefaultBaseUrlTheCheckAsksForTheVariableTheAdapterSends(String type, String variable)
            throws IOException, InterruptedException {
        ProviderConfig hosted = parsed("type: " + type);

        assertThat(wiring(Map.of()).missingCredentials(hosted))
                .contains("environment variable " + variable + " (apiKeyEnvVar) is not set");
        assertThat(wiring(Map.of(variable, SECRET)).missingCredentials(hosted)).isEmpty();
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(401));

            wiring(Map.of(variable, SECRET))
                    .apply(new ProviderConfig("p", baseUrl(server), type, hosted.apiKeyEnvVar()))
                    .invoke(chat());

            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getHeaders().toMultimap().toString() + request.getPath()).contains(SECRET);
        }
    }

    @ParameterizedTest
    @CsvSource(textBlock = TYPES)
    void theKeyIsSentWhenTheTypedBaseUrlIsTheDefaultAddress(String type, String variable) throws IOException, InterruptedException {
        String address = BuiltInProviderTypes.settingsOf(type).orElseThrow().defaultBaseUrl().orElseThrow();
        ProviderConfig copied = parsed("type: " + type + "\nbaseUrl: " + address);
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(401));

            wiring(Map.of(variable, SECRET))
                    .apply(new ProviderConfig("p", baseUrl(server), type, copied.apiKeyEnvVar()))
                    .invoke(chat());

            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getHeaders().toMultimap().toString() + request.getPath()).contains(SECRET);
        }
    }

    private ProviderAdapterResolver wiring(Map<String, String> environment) {
        return ProviderAdapters.resolver(new AetherProperties.Anthropic(1234, 0), List.of(),
                ProviderAdapterResolver.systemContext().withEnvironment(environment).withUserHome(home), name -> Optional.empty());
    }

    private static ProviderConfig parsed(String settings) {
        String yaml = "providers:\n  p:\n" + settings.indent(4) + "routes: []\n";
        return new RoutingYamlParser().parse(yaml).providers().get("p");
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }
}
