package com.aether.gateway.starter;

import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockWebServer;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** An application on the starter with one provider of every built-in type, all talking to one stand-in server, and a route to each. */
final class EveryProviderType {

    static final String MODEL = "the-routed-model";

    /** The settings each provider needs besides its type; the names are the types, with one more row for Vertex's other publisher. */
    private static final Map<String, String> PROVIDERS = providers();

    private static Map<String, String> providers() {
        Map<String, String> settings = new TreeMap<>();
        Stream.of("mock", "openai", "openai-compatible", "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere",
                        "ollama", "gemini", "anthropic")
                .forEach(type -> settings.put(type, "type: " + type + ", baseUrl: BASE"));
        settings.put("echo", "type: echo");
        settings.put("azure-openai", "type: azure-openai, endpoint: BASE");
        settings.put("bedrock", "type: bedrock, region: us-east-1, baseUrl: BASE");
        settings.put("bedrock-converse", "type: bedrock-converse, region: us-east-1, baseUrl: BASE");
        settings.put("vertex", "type: vertex, region: us-central1, project: p1, credentials: default, baseUrl: BASE");
        settings.put("vertex-gemini", "type: vertex, publisher: google, region: us-central1, project: p1, credentials: default, baseUrl: BASE");
        return settings;
    }

    interface Check {
        void on(ChatCompletionUseCase chat, ChatStreamUseCase stream, CostEstimator costs) throws Exception;
    }

    private EveryProviderType() {
    }

    static Set<String> names() {
        return PROVIDERS.keySet();
    }

    static String routeTo(String provider) {
        return "route-to-" + provider;
    }

    /** Every model costs one dollar per million tokens in and two per million out. */
    static void withStarter(Path dir, Dispatcher standIns, Check check) throws IOException {
        withStarter(dir, standIns, new String[0], check);
    }

    static void withStarter(Path dir, Dispatcher standIns, String[] settings, Check check) throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(standIns);
            server.start();
            String baseUrl = "http://localhost:" + server.getPort();
            Path routing = Files.writeString(dir.resolve("routing.yaml"), routing(baseUrl));
            Path prices = Files.writeString(dir.resolve("prices.yaml"), """
                    models:
                      - { provider: "*", model: %s, inputPricePerMillion: 1.00, outputPricePerMillion: 2.00 }
                    """.formatted(MODEL));

            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
                    .withPropertyValues("aether.routing.location=file:" + routing, "aether.cost-model.location=file:" + prices,
                            "aether.security.allowed-provider-hosts=localhost")
                    .withPropertyValues(settings)
                    .withBean(ProviderAdapterContext.class, () -> ProviderAdapterResolver.systemContext()
                            .withUserHome(dir.resolve("empty-home"))
                            .withEnvironment(Map.of("AWS_ACCESS_KEY_ID", "AKID", "AWS_SECRET_ACCESS_KEY", "secret",
                                    "AZURE_OPENAI_API_KEY", "key", "GCE_METADATA_HOST", "localhost:" + server.getPort())))
                    .run(context -> check.on(context.getBean(ChatCompletionUseCase.class), context.getBean(ChatStreamUseCase.class),
                            context.getBean(CostEstimator.class)));
        }
    }

    private static String routing(String baseUrl) {
        String providers = PROVIDERS.entrySet().stream()
                .map(provider -> "  " + provider.getKey() + ": { " + provider.getValue().replace("BASE", baseUrl) + " }")
                .collect(Collectors.joining("\n"));
        String routes = PROVIDERS.keySet().stream()
                .map(name -> "  - { alias: route-to-" + name + ", chain: [ { provider: " + name + ", model: " + MODEL + " } ] }")
                .collect(Collectors.joining("\n"));
        return "providers:\n" + providers + "\nroutes:\n" + routes + "\n";
    }
}
