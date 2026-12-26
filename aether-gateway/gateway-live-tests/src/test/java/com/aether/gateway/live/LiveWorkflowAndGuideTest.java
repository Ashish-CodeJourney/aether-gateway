package com.aether.gateway.live;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The nightly workflow and the guide repeat what the provider catalogue
 * knows (provider ids, the variables each needs, default models). These
 * tests fail the normal build when one of them falls behind the catalogue,
 * because the workflow itself only ever runs on a schedule.
 */
class LiveWorkflowAndGuideTest {

    private static final Path REPO_ROOT = Path.of("..", "..");
    private static final String WORKFLOW = read(REPO_ROOT.resolve(".github/workflows/live-providers.yml"));
    private static final String GUIDE = read(REPO_ROOT.resolve("docs/guides/live-verification.md"));
    private static final Pattern MATRIX_ENTRY = Pattern.compile("- provider: (\\S+)\\s*\\n\\s*requires: ([A-Z0-9_ ]+)");

    @Test
    void the_workflow_has_a_matrix_job_per_provider_gated_on_exactly_the_variables_the_suite_requires() {
        Map<String, List<String>> gates = new LinkedHashMap<>();
        Matcher entry = MATRIX_ENTRY.matcher(WORKFLOW);
        while (entry.find()) {
            gates.put(entry.group(1), List.of(entry.group(2).strip().split(" +")));
        }

        assertThat(gates).isEqualTo(LiveProviders.all().stream()
                .collect(Collectors.toMap(LiveProvider::id, LiveProvider::requiredEnv, (a, b) -> a, LinkedHashMap::new)));
    }

    @Test
    void the_workflow_hands_every_secret_to_the_suite_from_a_repository_secret_of_the_same_name() {
        assertThat(LiveProviders.all()).allSatisfy(provider -> assertThat(provider.secretEnv())
                .allSatisfy(name -> assertThat(WORKFLOW).as(provider.id()).containsPattern(
                        Pattern.compile("^\\s+" + name + ": \\$\\{\\{ .*&& secrets\\." + name + " \\|\\| '' }}$", Pattern.MULTILINE))));
    }

    @Test
    void a_secret_only_reaches_the_job_of_a_provider_that_uses_it() {
        Pattern secretLine = Pattern.compile("^\\s+(AETHER_LIVE_[A-Z0-9_]+): \\$\\{\\{ (.*) && secrets\\.(AETHER_LIVE_[A-Z0-9_]+) \\|\\| '' }}$", Pattern.MULTILINE);
        Matcher line = secretLine.matcher(WORKFLOW);
        int secretLines = 0;
        while (line.find()) {
            secretLines++;
            String name = line.group(1);
            String condition = line.group(2);
            assertThat(line.group(3)).isEqualTo(name);
            assertThat(LiveProviders.all()).as(name + " is guarded by: " + condition).allSatisfy(provider ->
                    assertThat(admits(condition, provider.id())).as(provider.id()).isEqualTo(provider.secretEnv().contains(name)));
        }
        assertThat(secretLines).isEqualTo((int) LiveProviders.all().stream().flatMap(p -> p.secretEnv().stream()).distinct().count());
        assertThat(WORKFLOW.split("secrets\\.", -1)).as("no other use of the secrets context").hasSize(secretLines + 1);
    }

    @Test
    void every_model_override_can_be_set_as_a_repository_variable() {
        assertThat(LiveProviders.all()).allSatisfy(provider -> {
            assertThat(WORKFLOW).contains(provider.modelEnv() + ": ${{ vars." + provider.modelEnv() + " }}");
            if (provider.embeddings()) {
                assertThat(WORKFLOW).contains(provider.embeddingModelEnv() + ": ${{ vars." + provider.embeddingModelEnv() + " }}");
            }
        });
    }

    @Test
    void the_workflow_runs_nightly_and_on_request_and_never_for_a_pull_request() {
        assertThat(WORKFLOW).containsPattern("(?m)^on:\\n  schedule:\\n    - cron: ").containsPattern("(?m)^  workflow_dispatch:$");
        assertThat(WORKFLOW).doesNotContain("pull_request").doesNotContain("push:");
    }

    @Test
    void the_workflow_token_can_read_the_repository_and_only_the_summary_job_may_write_issues() {
        assertThat(WORKFLOW).containsPattern("(?m)^permissions:\\n  contents: read\\n");
        assertThat(WORKFLOW.split("issues: write", -1)).hasSize(2);
        assertThat(WORKFLOW.indexOf("issues: write")).isGreaterThan(WORKFLOW.indexOf("\n  summary:"));
        assertThat(WORKFLOW).doesNotContain("write-all").doesNotContain("contents: write");
    }

    @Test
    void the_workflow_caps_each_provider_job_below_the_suite_default_ceiling() {
        Matcher ceiling = Pattern.compile("AETHER_LIVE_MAX_REQUESTS: \"(\\d+)\"").matcher(WORKFLOW);

        assertThat(ceiling.find()).isTrue();
        assertThat(Integer.parseInt(ceiling.group(1))).isBetween(9, SpendGuard.DEFAULT_CEILING);
    }

    @Test
    void the_guide_names_every_provider_its_variables_and_its_default_models() {
        assertThat(LiveProviders.all()).allSatisfy(provider -> {
            assertThat(GUIDE).as(provider.id()).contains("`" + provider.id() + "`");
            assertThat(provider.secretEnv()).allSatisfy(name -> assertThat(GUIDE).contains("`" + name + "`"));
            assertThat(GUIDE).contains("`" + provider.modelEnv() + "`").contains("`" + provider.defaultModel() + "`");
            if (provider.embeddings()) {
                assertThat(GUIDE).contains("`" + provider.embeddingModelEnv() + "`");
            }
            if (provider.defaultEmbeddingModel() != null) {
                assertThat(GUIDE).contains("`" + provider.defaultEmbeddingModel() + "`");
            }
        });
    }

    @Test
    void the_guide_documents_every_setting_the_suite_reads() {
        assertThat(List.of(LiveSuite.PROVIDERS_SETTING, LiveSuite.BATCH_SETTING, LiveSuite.DRY_RUN_SETTING, SpendGuard.SETTING,
                "AETHER_LIVE_RESULTS_FILE", LiveProviders.AWS_REGION, LiveProviders.VERTEX_REGION, LiveProviders.AZURE_API_VERSION))
                .allSatisfy(name -> assertThat(GUIDE).contains("`" + name + "`"));
        assertThat(GUIDE).contains(SpendGuard.DEFAULT_CEILING + " requests").contains(LiveChecks.MAX_OUTPUT_TOKENS + " output tokens");
    }

    @Test
    void the_guide_describes_every_check_and_how_many_requests_a_run_sends() {
        assertThat(LiveCheck.values()).allSatisfy(check ->
                assertThat(GUIDE).as(check.label()).containsPattern("(?m)^\\| `" + check.label() + "` \\|"));
        int onlineChecks = LiveCheck.values().length - 1;
        assertThat(GUIDE).contains("at most " + onlineChecks + " requests, or " + (onlineChecks + 4) + " with the batch smoke");
        assertThat(WORKFLOW).contains("A full run of one provider is " + onlineChecks + " requests, " + (onlineChecks + 4) + " with the batch smoke");
    }

    @Test
    void the_providers_guide_links_to_the_live_verification_guide() {
        assertThat(read(REPO_ROOT.resolve("docs/guides/providers.md"))).contains("](live-verification.md)");
    }

    /** Evaluates the two guard shapes the workflow uses: {@code matrix.provider == 'x'} and {@code startsWith(matrix.provider, 'x')}. */
    private static boolean admits(String condition, String providerId) {
        Matcher equals = Pattern.compile("^matrix\\.provider == '([a-z-]+)'$").matcher(condition);
        if (equals.matches()) {
            return equals.group(1).equals(providerId);
        }
        Matcher prefix = Pattern.compile("^startsWith\\(matrix\\.provider, '([a-z-]+)'\\)$").matcher(condition);
        assertThat(prefix.matches()).as("unrecognised secret guard: " + condition).isTrue();
        return providerId.startsWith(prefix.group(1));
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
