package com.aether.gateway.live;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The workflow's job summary and tracking issue are rendered by
 * .github/scripts/live-summary.sh from the TSV files the suite writes.
 * Running the script here keeps its columns in step with the checks.
 */
class LiveSummaryScriptTest {

    private static final Path SCRIPT = Path.of("..", "..", ".github", "scripts", "live-summary.sh");

    private record Rendered(String markdown, String outputs) {
    }

    private static Rendered render(Path results, Path workDirectory) throws IOException, InterruptedException {
        Path outputs = workDirectory.resolve("github-output.txt");
        Files.writeString(outputs, "");
        ProcessBuilder builder = new ProcessBuilder("bash", SCRIPT.toAbsolutePath().normalize().toString(), results.toString());
        builder.environment().put("GITHUB_OUTPUT", outputs.toString());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String markdown = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(markdown).isZero();
        return new Rendered(markdown, Files.readString(outputs));
    }

    @Test
    void renders_a_provider_by_check_table_with_a_column_per_check(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));
        Files.writeString(results.resolve("openai.tsv"), String.join("\n",
                "openai\tchat\tpass\t", "openai\tstreaming\tpass\t", "openai\ttool-call\tfail\tthe reply carries no tool call",
                "openai\terror\tpass\t", "openai\tembeddings\tpass\t", "openai\tusage\tpass\t", "openai\tbatch\tskipped\topt-in: set AETHER_LIVE_BATCH=1", ""));
        Files.writeString(results.resolve("anthropic.tsv"), "anthropic\t*\tskipped\tnot configured: set AETHER_LIVE_ANTHROPIC_API_KEY\n");

        Rendered rendered = render(results, directory);

        String header = "| Provider | " + Arrays.stream(LiveCheck.values()).map(LiveCheck::label).collect(Collectors.joining(" | ")) + " |";
        assertThat(rendered.markdown().lines()).contains(
                header,
                "| `anthropic` | skipped | skipped | skipped | skipped | skipped | skipped | skipped |",
                "| `openai` | pass | pass | **FAIL** | pass | pass | pass | skipped |");
        assertThat(rendered.markdown())
                .contains("openai / tool-call: the reply carries no tool call")
                .contains("anthropic: not configured: set AETHER_LIVE_ANTHROPIC_API_KEY")
                .contains("openai / batch: opt-in: set AETHER_LIVE_BATCH=1");
        assertThat(rendered.outputs().lines()).containsExactlyInAnyOrder("passed=5", "failed=1", "skipped=8");
    }

    @Test
    void a_provider_whose_suite_never_reported_counts_as_failed(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));
        Files.writeString(results.resolve("groq.tsv"), "groq\t*\tfail\tthe suite did not report results (see the job log)\n");

        Rendered rendered = render(results, directory);

        assertThat(rendered.markdown().lines())
                .contains("| `groq` | **FAIL** | **FAIL** | **FAIL** | **FAIL** | **FAIL** | **FAIL** | **FAIL** |");
        assertThat(rendered.markdown()).contains("groq: the suite did not report results (see the job log)");
        assertThat(rendered.outputs().lines()).contains("passed=0", "failed=7");
    }

    @Test
    void provider_supplied_text_is_kept_inside_a_code_block_so_it_cannot_render_or_mention_anyone(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));
        Files.writeString(results.resolve("xai.tsv"), "xai\tchat\tfail\tprovider error x (HTTP 400): ping @someone | <b>bold</b>\n");

        String markdown = render(results, directory).markdown();

        int detail = markdown.indexOf("@someone");
        assertThat(markdown.substring(0, detail).split("```", -1).length % 2).as("the detail sits inside a fenced block").isZero();
        assertThat(markdown.lines().filter(line -> line.startsWith("|"))).noneMatch(line -> line.contains("@someone"));
    }

    @Test
    void a_row_that_reports_only_some_checks_shows_a_dash_for_the_rest_and_counts_only_what_ran(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));
        Files.writeString(results.resolve("ollama-gateway.tsv"), String.join("\n",
                "ollama-gateway\tchat\tpass\t", "ollama-gateway\tstreaming\tpass\t",
                "ollama-gateway\terror\tfail\tthe gateway answered HTTP 200 for a model Ollama does not have", ""));

        Rendered rendered = render(results, directory);

        assertThat(rendered.markdown().lines()).contains("| `ollama-gateway` | pass | pass | - | **FAIL** | - | - | - |");
        assertThat(rendered.markdown()).contains("ollama-gateway / error: the gateway answered HTTP 200 for a model Ollama does not have");
        assertThat(rendered.outputs().lines()).containsExactlyInAnyOrder("passed=2", "failed=1", "skipped=0");
    }

    @Test
    void with_no_result_files_it_says_so_and_reports_nothing_failed(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));

        Rendered rendered = render(results, directory);

        assertThat(rendered.markdown()).contains("No live verification results were produced");
        assertThat(rendered.outputs().lines()).containsExactlyInAnyOrder("passed=0", "failed=0", "skipped=0");
    }

    @Test
    void a_real_report_from_the_suite_renders_without_a_missing_cell(@TempDir Path directory) throws Exception {
        Path results = Files.createDirectory(directory.resolve("results"));
        var suite = LiveSuite.live(java.util.Map.of());
        suite.providers().forEach(provider -> Arrays.stream(LiveCheck.values()).forEach(check -> suite.verify(provider, check)));
        suite.writeReport(results.resolve("all.tsv"));

        Rendered rendered = render(results, directory);

        assertThat(rendered.markdown().lines().filter(line -> line.startsWith("| `")))
                .hasSize(LiveProviders.all().size())
                .allSatisfy(row -> assertThat(row).doesNotContain(" - "));
        assertThat(rendered.outputs().lines()).contains("skipped=" + LiveProviders.all().size() * LiveCheck.values().length);
    }
}
