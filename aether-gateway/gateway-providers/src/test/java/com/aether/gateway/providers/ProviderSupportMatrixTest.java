package com.aether.gateway.providers;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureCredential;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiSettings;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the published provider support matrix honest: every checked cell
 * in README.md and docs/guides/providers.md is compared with what the adapter
 * actually does when probed against a stub server. A cell that says
 * {@code 400} must be refused locally with a 400 before any upstream
 * call; a cell that says {@code yes} for embeddings or token counting
 * must reach the provider, and {@code no} must not.
 *
 * <p>The matrix also carries a maturity label per provider type (Stable,
 * Beta or Experimental, defined in docs/guides/feature-status.md). The
 * README, the providers guide and the feature status page must agree on
 * it, and a provider is Stable only when its row names a live test
 * against the real API.
 */
class ProviderSupportMatrixTest {

    private static final String MARKER = "<!-- provider-support-matrix -->";
    private static final String MATURITY_MARKER = "<!-- provider-maturity -->";
    private static final String FEATURE_STATUS = "docs/guides/feature-status.md";
    private static final List<String> MATURITY_LEVELS = List.of("stable", "beta", "experimental");
    private static final Path REPO_ROOT = Path.of("..", "..");
    private static final String TOOL =
            "{\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"parameters\":{\"type\":\"object\",\"properties\":{}}}}";
    private static final String PNG = "iVBORw0KGgo=";
    private static final String PDF = "JVBERi0xLjQK";

    private enum Outcome { REFUSED, SENT, NOT_SENT }

    private record Probe(String column, Function<ProviderAdapter, Outcome> run) {
    }

    private static final List<Probe> PROBES = List.of(
            new Probe("forced tool choice", adapter -> chat(adapter, request(List.of(new ChatMessage("user", "hi")), List.of(TOOL), "\"required\"", null, null))),
            new Probe("structured output", adapter -> chat(adapter, request(List.of(new ChatMessage("user", "hi")), List.of(), null, null,
                    new ResponseFormat.JsonSchema("answer", "{\"type\":\"object\",\"properties\":{}}", true)))),
            new Probe("reasoning", adapter -> chat(adapter, request(List.of(new ChatMessage("user", "hi")), List.of(), null, new ThinkingConfig(2048), null))),
            new Probe("inline images", adapter -> chat(adapter, attached(Attachment.inline(Attachment.Kind.IMAGE, "image/png", PNG)))),
            new Probe("image urls", adapter -> chat(adapter, attached(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png")))),
            new Probe("inline documents", adapter -> chat(adapter, attached(Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", PDF)))),
            new Probe("document urls", adapter -> chat(adapter, attached(Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/a.pdf")))),
            new Probe("embeddings", adapter -> called(() -> adapter.embed(new EmbeddingRequest("model", List.of("hi"), null)))),
            new Probe("batch api", adapter -> adapter.batches()
                    .map(batches -> called(() -> batches.retrieve("batch-probe")))
                    .orElse(Outcome.NOT_SENT)),
            new Probe("token counting", adapter -> called(() -> adapter.countInputTokens(
                    request(List.of(new ChatMessage("user", "hi")), List.of(), null, null, null)))));

    private static final Map<String, Function<String, ProviderAdapter>> PROVIDERS = providers();

    private static Map<String, Function<String, ProviderAdapter>> providers() {
        var credentials = AwsCredentialsProvider.fixed(new AwsCredentials("AKIDEXAMPLE", "secret", null));
        var map = new LinkedHashMap<String, Function<String, ProviderAdapter>>();
        map.put("openai-compatible", url -> new OpenAiCompatibleAdapter("p", url, "key", RestClient.builder(), WebClient.builder()));
        for (String preset : List.of("openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere")) {
            map.put(preset, url -> new OpenAiCompatibleAdapter("p", url, "key", OpenAiCompatiblePreset.forType(preset),
                    RestClient.builder(), WebClient.builder()));
        }
        map.put("gemini", url -> new GeminiAdapter("p", url, "key", RestClient.builder(), WebClient.builder()));
        map.put("vertex (google)", url -> new VertexAdapter(
                new VertexSettings("p", url, "proj", "us-east5", 1024, VertexPublisher.GOOGLE), () -> "token", RestClient.builder(), WebClient.builder()));
        map.put("anthropic", url -> new AnthropicAdapter("p", url, "key", 1024, RestClient.builder(), WebClient.builder()));
        map.put("vertex (anthropic)", url -> new VertexAdapter(
                new VertexSettings("p", url, "proj", "us-east5", 1024, VertexPublisher.ANTHROPIC), () -> "token", RestClient.builder(), WebClient.builder()));
        map.put("bedrock", url -> new BedrockAdapter(
                new BedrockSettings("p", url, "us-east-1", credentials, 1024), Clock.systemUTC(), RestClient.builder(), WebClient.builder()));
        map.put("bedrock-converse", url -> new BedrockConverseAdapter(
                new BedrockSettings("p", url, "us-east-1", credentials, 1024), Clock.systemUTC(), RestClient.builder(), WebClient.builder()));
        map.put("ollama", url -> new OllamaAdapter("p", url, null, RestClient.builder(), WebClient.builder()));
        map.put("azure-openai", url -> new AzureOpenAiAdapter(new AzureOpenAiSettings("p", url, "2024-10-21", Map.of()),
                AzureCredential.apiKey("key"), RestClient.builder(), WebClient.builder()));
        return map;
    }

    private record Table(String file, List<String> headers, Map<String, List<String>> rows) {
    }

    @Test
    void readme_and_providers_guide_each_publish_a_matrix_with_a_row_per_provider_type() {
        for (String file : List.of("README.md", "docs/guides/providers.md")) {
            Table table = table(file);
            assertThat(table.rows().keySet()).as(file).containsAll(PROVIDERS.keySet());
            assertThat(table.rows()).as(file).doesNotContainKey("azure");
        }
    }

    @Test
    void every_checked_cell_matches_what_the_adapter_does() {
        for (String file : List.of("README.md", "docs/guides/providers.md")) {
            Table table = table(file);
            PROVIDERS.forEach((provider, factory) -> PROBES.forEach(probe -> column(table, probe.column()).ifPresent(index -> {
                String cell = table.rows().get(provider).get(index).toLowerCase(Locale.ROOT);
                Outcome actual = probeAgainstStub(factory, probe);
                String where = file + ": " + provider + " / " + probe.column() + " = \"" + cell + "\"";
                switch (actual) {
                    case REFUSED -> assertThat(cell).as(where).startsWith("400");
                    case SENT -> assertThat(cell).as(where).doesNotStartWith("400").doesNotStartWith("no ").isNotEqualTo("no");
                    case NOT_SENT -> assertThat(cell).as(where).matches("^(no|n/a).*");
                }
            })));
        }
    }

    @Test
    void every_provider_type_carries_a_maturity_label_in_both_matrices() {
        for (String file : List.of("README.md", "docs/guides/providers.md")) {
            Table table = table(file);
            PROVIDERS.keySet().forEach(provider ->
                    assertThat(MATURITY_LEVELS).as(file + ": maturity of " + provider).contains(maturity(table, provider)));
        }
    }

    @Test
    void readme_providers_guide_and_feature_status_page_agree_on_every_provider_maturity() {
        Table guide = table("docs/guides/providers.md");
        Table readme = table("README.md");
        Table status = table(FEATURE_STATUS, MATURITY_MARKER);
        PROVIDERS.keySet().forEach(provider -> {
            assertThat(maturity(readme, provider)).as("README.md: maturity of " + provider).isEqualTo(maturity(guide, provider));
            assertThat(status.rows()).as(FEATURE_STATUS + " has a row for " + provider).containsKey(provider);
            assertThat(maturity(status, provider)).as(FEATURE_STATUS + ": maturity of " + provider).isEqualTo(maturity(guide, provider));
        });
    }

    @Test
    void a_provider_type_is_stable_only_when_its_row_names_a_live_test() {
        for (String file : List.of("README.md", "docs/guides/providers.md")) {
            Table table = table(file);
            int verified = column(table, "verified against").orElseThrow();
            PROVIDERS.keySet().stream()
                    .filter(provider -> maturity(table, provider).equals("stable"))
                    .forEach(provider -> assertThat(table.rows().get(provider).get(verified).toLowerCase(Locale.ROOT))
                            .as(file + ": " + provider + " is Stable, so it must be verified against a live test")
                            .contains("live"));
        }
    }

    private static String maturity(Table table, String provider) {
        int index = column(table, "maturity")
                .orElseThrow(() -> new AssertionError(table.file() + " has no Maturity column in its provider table"));
        return table.rows().get(provider).get(index).replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1").trim().toLowerCase(Locale.ROOT);
    }

    private static Optional<Integer> column(Table table, String name) {
        for (int i = 0; i < table.headers().size(); i++) {
            if (table.headers().get(i).toLowerCase(Locale.ROOT).startsWith(name)) {
                return Optional.of(i);
            }
        }
        return Optional.empty();
    }

    private static Table table(String file) {
        return table(file, MARKER);
    }

    private static Table table(String file, String marker) {
        List<String> lines = read(REPO_ROOT.resolve(file));
        int start = lines.indexOf(marker);
        assertThat(start).as(file + " has a " + marker + " line before its provider table").isGreaterThanOrEqualTo(0);
        List<String> tableLines = lines.subList(start + 1, lines.size()).stream()
                .dropWhile(String::isBlank)
                .takeWhile(line -> line.startsWith("|"))
                .toList();
        List<String> headers = cells(tableLines.get(0));
        var rows = new LinkedHashMap<String, List<String>>();
        tableLines.stream().skip(2).map(ProviderSupportMatrixTest::cells).forEach(row -> rows.put(rowKey(row.get(0)), row));
        return new Table(file, headers, rows);
    }

    private static String rowKey(String label) {
        return label.replace("`", "").replaceAll("\\[\\^?[^]]*]", "").replace("publisher ", "").replaceAll("\\(also [^)]*\\)", "").trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> cells(String line) {
        String trimmed = line.trim();
        return Arrays.stream(trimmed.substring(1, trimmed.length() - 1).split("\\|", -1)).map(String::trim).toList();
    }

    private static List<String> read(Path path) {
        try {
            return Files.readAllLines(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Outcome probeAgainstStub(Function<String, ProviderAdapter> factory, Probe probe) {
        try (var server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(500).setBody("{}");
                }
            });
            server.start();
            Outcome outcome = probe.run().apply(factory.apply(server.url("/").toString().replaceAll("/$", "")));
            if (outcome == Outcome.REFUSED) {
                assertThat(server.getRequestCount()).as("a refusal is decided before any upstream call").isZero();
                return Outcome.REFUSED;
            }
            return server.getRequestCount() > 0 ? Outcome.SENT : Outcome.NOT_SENT;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Outcome chat(ProviderAdapter adapter, ChatCompletionRequest request) {
        ProviderResponse response = adapter.invoke(request);
        return response instanceof ProviderResponse.ProviderError error && error.httpStatus() == 400 ? Outcome.REFUSED : Outcome.SENT;
    }

    private static Outcome called(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException ignored) {
            // only whether the provider was reached matters here
        }
        return Outcome.SENT;
    }

    private static ChatCompletionRequest attached(Attachment attachment) {
        return request(List.of(new ChatMessage("user", "describe", List.of(), null, null, List.of(), List.of(attachment))), List.of(), null, null, null);
    }

    private static ChatCompletionRequest request(
            List<ChatMessage> messages, List<String> tools, String toolChoice, ThinkingConfig thinking, ResponseFormat format) {
        return new ChatCompletionRequest("model", messages, false, null, tools, toolChoice, thinking, GenerationOptions.NONE, format);
    }
}
