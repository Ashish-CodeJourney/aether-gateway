package com.aether.gateway.live;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiveProviderCatalogueTest {

    private static final Path PROVIDERS_GUIDE = Path.of("..", "..", "docs", "guides", "providers.md");
    private static final String MATRIX_MARKER = "<!-- provider-support-matrix -->";
    private static final Map<String, String> MATRIX_ROW = Map.of(
            "openai", "openai-compatible",
            "vertex", "vertex (anthropic)",
            "vertex-google", "vertex (google)");

    @Test
    void covers_every_provider_type_with_a_server_to_verify_and_leaves_the_in_process_ones_out() {
        assertThat(LiveProviders.all()).extracting(LiveProvider::id).containsExactly(
                "openai", "anthropic", "gemini", "vertex", "vertex-google", "bedrock", "bedrock-converse", "azure-openai",
                "groq", "mistral", "openrouter", "deepseek", "xai", "together", "cohere", "ollama");
    }

    @Test
    void ollama_needs_only_the_address_of_a_server_and_no_secret() {
        LiveProvider ollama = LiveProviders.byId("ollama");

        assertThat(ollama.requiredEnv()).containsExactly("AETHER_LIVE_OLLAMA_BASE_URL");
        assertThat(ollama.secretEnv()).isEmpty();
        assertThat(ollama.mockable()).as("mock-provider does not speak Ollama's wire format").isFalse();
    }

    @Test
    void ollama_is_ready_from_a_base_url_alone_with_its_pinned_small_models() {
        var target = LiveProviders.byId("ollama").resolve(
                LiveEnv.of(Map.of("AETHER_LIVE_OLLAMA_BASE_URL", "http://localhost:11434")), GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(target).isInstanceOfSatisfying(LiveTarget.Ready.class, ready -> {
            assertThat(ready.adapter().providerName()).isEqualTo("live-ollama");
            assertThat(ready.model()).isEqualTo("qwen2.5:0.5b-instruct-q4_K_M");
            assertThat(ready.embeddingModel()).contains("all-minilm:22m-l6-v2-fp16");
        });
    }

    @Test
    void every_hosted_provider_is_gated_on_at_least_one_secret() {
        assertThat(LiveProviders.all()).filteredOn(provider -> !provider.id().equals("ollama"))
                .allSatisfy(provider -> assertThat(provider.secretEnv()).as(provider.id()).isNotEmpty());
    }

    @Test
    void a_provider_with_no_credentials_in_the_environment_is_not_configured_and_names_what_is_missing() {
        var target = LiveProviders.byId("bedrock").resolve(LiveEnv.of(Map.of()), GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(target).isEqualTo(new LiveTarget.NotConfigured(
                List.of("AETHER_LIVE_AWS_ACCESS_KEY_ID", "AETHER_LIVE_AWS_SECRET_ACCESS_KEY")));
    }

    @Test
    void a_blank_credential_counts_as_missing() {
        var env = LiveEnv.of(Map.of("AETHER_LIVE_AWS_ACCESS_KEY_ID", "AKIDEXAMPLE", "AETHER_LIVE_AWS_SECRET_ACCESS_KEY", "  "));

        var target = LiveProviders.byId("bedrock").resolve(env, GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(target).isEqualTo(new LiveTarget.NotConfigured(List.of("AETHER_LIVE_AWS_SECRET_ACCESS_KEY")));
    }

    @Test
    void every_provider_is_skipped_rather_than_built_when_the_environment_is_empty() {
        var http = GuardedHttp.limitedTo(new SpendGuard(1));

        assertThat(LiveProviders.all())
                .allSatisfy(provider -> assertThat(provider.resolve(LiveEnv.of(Map.of()), http))
                        .as(provider.id())
                        .isInstanceOfSatisfying(LiveTarget.NotConfigured.class,
                                target -> assertThat(target.missingEnv()).isEqualTo(provider.requiredEnv())));
    }

    @Test
    void a_configured_provider_is_ready_with_its_cheap_default_models() {
        var target = LiveProviders.byId("openai").resolve(
                LiveEnv.of(Map.of("AETHER_LIVE_OPENAI_API_KEY", "sk-test")), GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(target).isInstanceOfSatisfying(LiveTarget.Ready.class, ready -> {
            assertThat(ready.adapter().providerName()).isEqualTo("live-openai");
            assertThat(ready.model()).isEqualTo("gpt-4.1-mini");
            assertThat(ready.embeddingModel()).contains("text-embedding-3-small");
        });
    }

    @Test
    void models_are_overridable_from_the_environment() {
        var env = LiveEnv.of(Map.of(
                "AETHER_LIVE_OPENAI_API_KEY", "sk-test",
                "AETHER_LIVE_OPENAI_MODEL", "gpt-5-nano",
                "AETHER_LIVE_OPENAI_EMBEDDING_MODEL", "text-embedding-3-large"));

        var target = LiveProviders.byId("openai").resolve(env, GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(target).isInstanceOfSatisfying(LiveTarget.Ready.class, ready -> {
            assertThat(ready.model()).isEqualTo("gpt-5-nano");
            assertThat(ready.embeddingModel()).contains("text-embedding-3-large");
        });
    }

    @Test
    void an_embeddings_provider_with_no_default_embedding_model_has_none_until_one_is_named() {
        var together = LiveProviders.byId("together");

        var byDefault = together.resolve(LiveEnv.of(Map.of("AETHER_LIVE_TOGETHER_API_KEY", "key")), GuardedHttp.limitedTo(new SpendGuard(1)));
        var named = together.resolve(LiveEnv.of(Map.of(
                "AETHER_LIVE_TOGETHER_API_KEY", "key",
                "AETHER_LIVE_TOGETHER_EMBEDDING_MODEL", "my-dedicated-endpoint")), GuardedHttp.limitedTo(new SpendGuard(1)));

        assertThat(((LiveTarget.Ready) byDefault).embeddingModel()).isEmpty();
        assertThat(((LiveTarget.Ready) named).embeddingModel()).contains("my-dedicated-endpoint");
    }

    @Test
    void every_cloud_and_keyed_provider_can_be_built_from_its_documented_variables_alone() {
        var env = LiveEnv.of(Map.ofEntries(
                Map.entry("AETHER_LIVE_ANTHROPIC_API_KEY", "key"),
                Map.entry("AETHER_LIVE_GEMINI_API_KEY", "key"),
                Map.entry("AETHER_LIVE_AWS_ACCESS_KEY_ID", "AKIDEXAMPLE"),
                Map.entry("AETHER_LIVE_AWS_SECRET_ACCESS_KEY", "secret"),
                Map.entry("AETHER_LIVE_AZURE_OPENAI_ENDPOINT", "https://example.openai.azure.com"),
                Map.entry("AETHER_LIVE_AZURE_OPENAI_API_KEY", "key"),
                Map.entry("AETHER_LIVE_GROQ_API_KEY", "key")));
        var http = GuardedHttp.limitedTo(new SpendGuard(1));

        assertThat(List.of("anthropic", "gemini", "bedrock", "bedrock-converse", "azure-openai", "groq"))
                .allSatisfy(id -> assertThat(LiveProviders.byId(id).resolve(env, http))
                        .as(id)
                        .isInstanceOfSatisfying(LiveTarget.Ready.class,
                                ready -> assertThat(ready.adapter().providerName()).isEqualTo("live-" + id)));
    }

    @Test
    void secret_variables_include_every_required_credential() {
        assertThat(LiveProviders.all()).filteredOn(provider -> !provider.secretEnv().isEmpty())
                .allSatisfy(provider -> assertThat(provider.secretEnv()).as(provider.id()).containsAll(provider.requiredEnv()));
        assertThat(LiveProviders.byId("bedrock").secretEnv()).contains("AETHER_LIVE_AWS_SESSION_TOKEN");
    }

    @Test
    void an_unknown_provider_id_is_refused_with_the_known_ones_listed() {
        assertThatThrownBy(() -> LiveProviders.byId("echo"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("echo")
                .hasMessageContaining("openai");
    }

    /** Embeddings are checked exactly where the published provider support matrix says they are supported. */
    @Test
    void the_embeddings_check_follows_the_provider_support_matrix() {
        List<String> table = matrixLines();
        int embeddingsColumn = cells(table.get(0)).stream().map(header -> header.toLowerCase(Locale.ROOT)).toList().indexOf("embeddings");
        assertThat(embeddingsColumn).as("the matrix has an Embeddings column").isPositive();

        assertThat(LiveProviders.all()).allSatisfy(provider -> {
            String rowKey = MATRIX_ROW.getOrDefault(provider.id(), provider.id());
            List<String> row = table.stream().skip(2).map(LiveProviderCatalogueTest::cells)
                    .filter(cells -> rowKey(cells.get(0)).equals(rowKey))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no matrix row for " + provider.id()));
            assertThat(provider.embeddings())
                    .as(provider.id() + " embeddings cell is \"" + row.get(embeddingsColumn) + "\"")
                    .isEqualTo(row.get(embeddingsColumn).toLowerCase(Locale.ROOT).startsWith("yes"));
        });
    }

    /** The tool-call check forces the tool exactly where the matrix says a tool choice can be forced, and asks for it elsewhere. */
    @Test
    void the_tool_call_check_forces_the_tool_where_the_provider_support_matrix_says_it_can_be_forced() {
        List<String> table = matrixLines();
        int forcedColumn = cells(table.get(0)).stream().map(header -> header.toLowerCase(Locale.ROOT)).toList().indexOf("forced tool choice");
        assertThat(forcedColumn).as("the matrix has a Forced tool choice column").isPositive();

        assertThat(LiveProviders.all()).allSatisfy(provider -> {
            String rowKey = MATRIX_ROW.getOrDefault(provider.id(), provider.id());
            List<String> row = table.stream().skip(2).map(LiveProviderCatalogueTest::cells)
                    .filter(cells -> rowKey(cells.get(0)).equals(rowKey))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no matrix row for " + provider.id()));
            assertThat(provider.forcedToolChoice())
                    .as(provider.id() + " forced tool choice cell is \"" + row.get(forcedColumn) + "\"")
                    .isEqualTo(row.get(forcedColumn).toLowerCase(Locale.ROOT).startsWith("yes"));
        });
        assertThat(LiveProviders.byId("ollama").forcedToolChoice()).isFalse();
    }

    /** A provider the nightly run verifies without a secret has live evidence from every run, so the matrix must not call it stub-only. */
    @Test
    void the_matrix_names_the_nightly_live_suite_for_every_provider_it_verifies_without_a_secret() {
        List<String> table = matrixLines();
        int verifiedColumn = cells(table.get(0)).stream().map(header -> header.toLowerCase(Locale.ROOT)).toList().indexOf("verified against");
        assertThat(verifiedColumn).as("the matrix has a Verified against column").isPositive();

        assertThat(LiveProviders.all()).filteredOn(provider -> provider.secretEnv().isEmpty()).isNotEmpty().allSatisfy(provider -> {
            List<String> row = table.stream().skip(2).map(LiveProviderCatalogueTest::cells)
                    .filter(cells -> rowKey(cells.get(0)).equals(provider.id()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no matrix row for " + provider.id()));
            assertThat(row.get(verifiedColumn)).as(provider.id() + " is verified against").contains("nightly live suite");
        });
    }

    private static List<String> matrixLines() {
        List<String> lines = read(PROVIDERS_GUIDE);
        int start = lines.indexOf(MATRIX_MARKER);
        assertThat(start).as("docs/guides/providers.md has a " + MATRIX_MARKER + " line").isNotNegative();
        return lines.subList(start + 1, lines.size()).stream()
                .dropWhile(String::isBlank)
                .takeWhile(line -> line.startsWith("|"))
                .toList();
    }

    private static String rowKey(String label) {
        return label.replace("`", "").replaceAll("\\[\\^?[^]]*]", "").replace("publisher ", "")
                .replaceAll("\\(also [^)]*\\)", "").trim().toLowerCase(Locale.ROOT);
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
}
