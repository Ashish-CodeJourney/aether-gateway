package com.aether.gateway.live;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aether.gateway.live.LiveResult.Status.FAIL;
import static com.aether.gateway.live.LiveResult.Status.PASS;
import static com.aether.gateway.live.LiveResult.Status.SKIPPED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The live suite, unchanged, with mock-provider standing in for every
 * provider that speaks the OpenAI wire format. It runs in the normal
 * build with no credentials, so the harness, the checks and the request
 * accounting are exercised over real HTTP on every commit.
 */
class DryRunAgainstMockProviderTest {

    private static final Set<String> MOCKABLE =
            Set.of("openai", "groq", "mistral", "openrouter", "deepseek", "xai", "together", "cohere");

    private static MockProviderProcess mock;

    @BeforeAll
    static void startMockProvider() throws Exception {
        mock = MockProviderProcess.start();
    }

    @AfterAll
    static void stopMockProvider() {
        mock.close();
    }

    private static List<LiveResult> runAll(LiveSuite suite) {
        return suite.providers().stream()
                .flatMap(provider -> Arrays.stream(LiveCheck.values()).map(check -> suite.verify(provider, check)))
                .toList();
    }

    private static LiveResult.Status statusOf(List<LiveResult> results, String provider, LiveCheck check) {
        return results.stream()
                .filter(result -> result.provider().equals(provider) && result.check() == check)
                .findFirst().orElseThrow().status();
    }

    @Test
    void the_whole_suite_passes_against_mock_provider_with_no_credentials_at_all() {
        var suite = LiveSuite.dryRun(mock.baseUrl(), Map.of());

        List<LiveResult> results = runAll(suite);

        assertThat(results).filteredOn(result -> result.status() == FAIL).isEmpty();
        assertThat(MOCKABLE).allSatisfy(provider -> {
            assertThat(statusOf(results, provider, LiveCheck.CHAT)).as(provider + " chat").isEqualTo(PASS);
            assertThat(statusOf(results, provider, LiveCheck.STREAMING)).as(provider + " streaming").isEqualTo(PASS);
            assertThat(statusOf(results, provider, LiveCheck.TOOL_CALL)).as(provider + " tool-call").isEqualTo(PASS);
            assertThat(statusOf(results, provider, LiveCheck.ERROR)).as(provider + " error").isEqualTo(PASS);
            assertThat(statusOf(results, provider, LiveCheck.USAGE)).as(provider + " usage").isEqualTo(PASS);
        });
        assertThat(List.of("openai", "mistral", "openrouter", "cohere"))
                .allSatisfy(provider -> assertThat(statusOf(results, provider, LiveCheck.EMBEDDINGS)).as(provider).isEqualTo(PASS));
        assertThat(List.of("groq", "deepseek", "xai", "together"))
                .allSatisfy(provider -> assertThat(statusOf(results, provider, LiveCheck.EMBEDDINGS)).as(provider).isEqualTo(SKIPPED));
        assertThat(List.of("openai", "groq"))
                .allSatisfy(provider -> assertThat(statusOf(results, provider, LiveCheck.BATCH)).as(provider).isEqualTo(PASS));
        assertThat(statusOf(results, "mistral", LiveCheck.BATCH)).isEqualTo(SKIPPED);
    }

    @Test
    void every_request_the_suite_sends_is_counted_one_per_check_and_four_per_batch_smoke() {
        var suite = LiveSuite.dryRun(mock.baseUrl(), Map.of());

        runAll(suite);

        int chatStreamingToolCallErrorAndUsage = MOCKABLE.size() * 5;
        int embeddings = 4;
        int batchSmokes = 2 * 4;
        assertThat(suite.requestsSent()).isEqualTo(chatStreamingToolCallErrorAndUsage + embeddings + batchSmokes);
    }

    @Test
    void providers_mock_provider_cannot_stand_in_for_are_skipped_with_that_reason() {
        var suite = LiveSuite.dryRun(mock.baseUrl(), Map.of(
                "AETHER_LIVE_PROVIDERS", "anthropic,bedrock,vertex,gemini,azure-openai,ollama",
                "AETHER_LIVE_OLLAMA_BASE_URL", "http://localhost:11434"));

        List<LiveResult> results = runAll(suite);

        assertThat(results).hasSize(6 * LiveCheck.values().length).allSatisfy(result -> {
            assertThat(result.status()).isEqualTo(SKIPPED);
            assertThat(result.detail()).isEqualTo("dry run: mock-provider does not speak this provider's wire format");
        });
        assertThat(suite.requestsSent()).isZero();
    }

    @Test
    void a_dry_run_takes_no_credential_or_endpoint_from_the_real_environment() {
        var realEnvironment = Map.of(
                "AETHER_LIVE_OPENAI_API_KEY", "sk-real-key",
                "AETHER_LIVE_OPENAI_BASE_URL", "https://api.openai.com/v1",
                "AETHER_LIVE_ANTHROPIC_API_KEY", "sk-ant-real-key",
                "AETHER_LIVE_PROVIDERS", "openai,anthropic",
                "AETHER_LIVE_MAX_REQUESTS", "7");

        Map<String, String> used = LiveSuite.dryRunEnvironment("http://localhost:1234", realEnvironment).values();

        assertThat(used.values()).doesNotContain("sk-real-key", "sk-ant-real-key", "https://api.openai.com/v1");
        assertThat(used).containsEntry("AETHER_LIVE_OPENAI_BASE_URL", "http://localhost:1234/v1")
                .containsEntry("AETHER_LIVE_PROVIDERS", "openai,anthropic")
                .containsEntry("AETHER_LIVE_MAX_REQUESTS", "7")
                .doesNotContainKey("AETHER_LIVE_ANTHROPIC_API_KEY");
        assertThat(used.entrySet()).filteredOn(entry -> entry.getKey().endsWith("_BASE_URL"))
                .allSatisfy(entry -> assertThat(entry.getValue()).startsWith("http://localhost:1234/"));
    }

    @Test
    void the_request_ceiling_stops_real_http_requests_in_the_middle_of_a_check() {
        var suite = LiveSuite.dryRun(mock.baseUrl(), Map.of("AETHER_LIVE_PROVIDERS", "openai", "AETHER_LIVE_MAX_REQUESTS", "7"));

        List<LiveResult> results = runAll(suite);

        assertThat(results).extracting(LiveResult::status).containsExactly(PASS, PASS, PASS, PASS, PASS, PASS, FAIL);
        assertThat(results.getLast().detail()).startsWith("spend ceiling of 7 request(s) per run reached");
        assertThat(suite.requestsSent()).isEqualTo(7);
    }

    @Test
    void nothing_the_run_prints_or_reports_contains_the_api_key(@TempDir Path directory) throws IOException {
        var printed = new ByteArrayOutputStream();
        PrintStream out = System.out;
        PrintStream err = System.err;
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
        Path resultsFile = directory.resolve("nested").resolve("openai.tsv");
        try {
            var suite = LiveSuite.dryRun(mock.baseUrl(), Map.of("AETHER_LIVE_PROVIDERS", "openai,deepseek"));
            runAll(suite);
            suite.writeReport(resultsFile);
            System.out.print(suite.report());
        } finally {
            System.setOut(out);
            System.setErr(err);
        }

        assertThat(printed.toString(StandardCharsets.UTF_8)).contains("openai\tchat\tpass").doesNotContain(LiveSuite.DRY_RUN_API_KEY);
        assertThat(Files.readString(resultsFile)).contains("deepseek\tusage\tpass").doesNotContain(LiveSuite.DRY_RUN_API_KEY);
    }
}
