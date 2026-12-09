package com.aether.gateway.bench;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.tiering.HeuristicTierClassifier;
import com.aether.gateway.core.domain.tiering.Tier;
import com.aether.gateway.core.domain.tiering.TierDecision;
import com.aether.gateway.core.domain.tiering.TierMode;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import com.aether.gateway.core.domain.tiering.TierSavings;
import com.aether.gateway.core.domain.tiering.TierSelector;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Experiment 9 (issue #28): replays the full corpus through a tiered route
 * using the real {@link HeuristicTierClassifier} defaults, {@link TierSelector}
 * and {@link TierSavings}, and compares spend with always using the strong
 * tier. It runs once per vendor pairing of a small and a frontier model,
 * priced as in {@code cost-model.yaml} when written.
 *
 * <p>Token counts are estimates, as in experiment 8: input tokens are
 * {@code max(1, promptLength / 4)} and output tokens are a fixed 12. The
 * experiment measures routing and cost only, not answer quality.
 */
class TieredRoutingSimulationExperimentTest {

    private static final long ASSUMED_OUTPUT_TOKENS = 12;

    private record Pairing(String name, ModelPricing cheap, ModelPricing strong) {
    }

    private static final List<Pairing> PAIRINGS = List.of(
            new Pairing("anthropic",
                    new ModelPricing("*", "claude-haiku-5-5", new BigDecimal("0.1"), new BigDecimal("0.5")),
                    new ModelPricing("*", "claude-opus-5-5", new BigDecimal("4"), new BigDecimal("20"))),
            new Pairing("gemini",
                    new ModelPricing("*", "gemini-3.5-flash-lite", new BigDecimal("0.3"), new BigDecimal("2.5")),
                    new ModelPricing("*", "gemini-4-carbon", new BigDecimal("4"), new BigDecimal("20"))),
            new Pairing("openai",
                    new ModelPricing("*", "gpt-5.4-nano", new BigDecimal("0.2"), new BigDecimal("1.25")),
                    new ModelPricing("*", "gpt-5.5", new BigDecimal("5"), new BigDecimal("30"))));

    private static final TierPolicy POLICY = new TierPolicy("cheap", "strong", TierMode.ACTIVE, HeuristicTierClassifier.defaults());

    private record Row(String pairing, String bucket, long requests, long cheapRequests, BigDecimal strongOnlyUsd, BigDecimal tieredUsd,
                       BigDecimal savedUsd) {
    }

    @Test
    void replaysTheCorpusThroughATieredRouteAndReportsSpendAgainstTheStrongTier() throws IOException {
        Path corpusDir = Path.of("../../benchmark/corpus").toAbsolutePath().normalize();
        Path resultsDir = ResultsDirectory.fromEnvironment();
        Files.createDirectories(resultsDir);

        List<BenchmarkCorpusEntry> entries = Stream.of("near-duplicates.jsonl", "adversarial-near-misses.jsonl", "unrelated.jsonl", "long-context.jsonl")
                .flatMap(file -> load(corpusDir.resolve(file)).stream())
                .toList();
        assertThat(entries).hasSizeGreaterThanOrEqualTo(500);

        Map<String, Tier> decisions = entries.stream().collect(Collectors.toMap(
                BenchmarkCorpusEntry::id, entry -> TierSelector.decide(POLICY, requestFor(entry), Optional.empty()).effective(),
                (first, second) -> first));

        List<Row> rows = PAIRINGS.stream()
                .flatMap(pairing -> Stream.concat(
                        entries.stream().collect(Collectors.groupingBy(BenchmarkCorpusEntry::bucket)).entrySet().stream()
                                .sorted(Map.Entry.comparingByKey())
                                .map(bucket -> row(pairing, bucket.getKey(), bucket.getValue(), decisions)),
                        Stream.of(row(pairing, "all", entries, decisions))))
                .toList();

        List<Row> totals = rows.stream().filter(row -> row.bucket().equals("all")).toList();
        assertThat(totals).allSatisfy(total -> {
            assertThat(total.tieredUsd().add(total.savedUsd())).isEqualByComparingTo(total.strongOnlyUsd());
            assertThat(total.savedUsd()).isPositive();
            assertThat(total.cheapRequests()).isPositive().isLessThan(total.requests());
        });
        assertThat(rows.stream().filter(row -> row.bucket().equals("long-context")))
                .allSatisfy(row -> assertThat(row.cheapRequests()).isZero());

        Files.writeString(resultsDir.resolve("experiment-9-tiered-routing.csv"), csv(rows), StandardCharsets.UTF_8);
        Files.writeString(resultsDir.resolve("experiment-9-tiered-routing.md"), report(entries.size(), rows), StandardCharsets.UTF_8);
    }

    private static List<BenchmarkCorpusEntry> load(Path file) {
        try {
            return CorpusLoader.load(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ChatCompletionRequest requestFor(BenchmarkCorpusEntry entry) {
        return new ChatCompletionRequest("smart", List.of(new ChatMessage("user", entry.prompt())), false, null, List.of(), null);
    }

    private static Row row(Pairing pairing, String bucket, List<BenchmarkCorpusEntry> entries, Map<String, Tier> decisions) {
        Function<BenchmarkCorpusEntry, BigDecimal> strongCost = entry -> cost(pairing.strong(), entry);
        BigDecimal strongOnly = entries.stream().map(strongCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal tiered = BigDecimal.ZERO;
        BigDecimal saved = BigDecimal.ZERO;
        long cheap = 0;
        for (BenchmarkCorpusEntry entry : entries) {
            Tier tier = decisions.get(entry.id());
            BigDecimal actual = cost(tier == Tier.CHEAP ? pairing.cheap() : pairing.strong(), entry);
            tiered = tiered.add(actual);
            saved = saved.add(TierSavings.estimate(new TierDecision(tier, tier, tier.label(), TierDecision.Source.CLASSIFIER),
                    actual, Optional.of(strongCost.apply(entry))));
            cheap += tier == Tier.CHEAP ? 1 : 0;
        }
        return new Row(pairing.name(), bucket, entries.size(), cheap, strongOnly, tiered, saved);
    }

    private static BigDecimal cost(ModelPricing pricing, BenchmarkCorpusEntry entry) {
        return CostCalculator.costUsd(pricing, Math.max(1, entry.prompt().length() / 4), ASSUMED_OUTPUT_TOKENS);
    }

    private static String csv(List<Row> rows) {
        return "pairing,bucket,requests,cheap_requests,strong_only_usd,tiered_usd,estimated_savings_usd\n" + rows.stream()
                .map(row -> "%s,%s,%d,%d,%s,%s,%s".formatted(row.pairing(), row.bucket(), row.requests(), row.cheapRequests(),
                        row.strongOnlyUsd().toPlainString(), row.tieredUsd().toPlainString(), row.savedUsd().toPlainString()))
                .collect(Collectors.joining("\n", "", "\n"));
    }

    private static String report(int corpusSize, List<Row> rows) {
        String table = rows.stream()
                .map(row -> "| %s | %s | %d | %d (%.0f%%) | $%s | $%s | %.1f%% |".formatted(
                        row.pairing(), row.bucket(), row.requests(), row.cheapRequests(), 100.0 * row.cheapRequests() / row.requests(),
                        row.strongOnlyUsd().toPlainString(), row.tieredUsd().toPlainString(),
                        row.strongOnlyUsd().signum() == 0 ? 0.0 : 100.0 * row.savedUsd().doubleValue() / row.strongOnlyUsd().doubleValue()))
                .collect(Collectors.joining("\n"));
        return """
                # Experiment 9: tiered routing cost simulation

                Issue #28. Generated by `TieredRoutingSimulationExperimentTest`, replaying all %d
                corpus entries through an active tiered route with the default heuristic classifier
                (`maxPromptChars` %d, `maxMessages` %d) and the real `TierSelector` and `TierSavings`,
                for a small and a frontier model from three vendors, priced as in `cost-model.yaml`.
                Tokens are estimated (prompt length / 4 in, 12 out). This measures routing and cost
                only, not answer quality.

                Raw data: `experiment-9-tiered-routing.csv`.

                | Pairing | Bucket | Requests | Cheap tier | Strong tier only | Tiered | Saved |
                |---|---|---|---|---|---|---|
                %s
                """.formatted(corpusSize, HeuristicTierClassifier.DEFAULT_MAX_PROMPT_CHARS, HeuristicTierClassifier.DEFAULT_MAX_MESSAGES, table);
    }
}
