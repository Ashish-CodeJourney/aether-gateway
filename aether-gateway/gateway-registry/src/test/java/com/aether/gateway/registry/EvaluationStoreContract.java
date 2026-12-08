package com.aether.gateway.registry;

import com.aether.gateway.core.domain.eval.EvalCase;
import com.aether.gateway.core.domain.eval.EvalCaseResult;
import com.aether.gateway.core.domain.eval.EvalRun;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.domain.eval.Expectation;
import com.aether.gateway.core.port.EvaluationStorePort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class EvaluationStoreContract {

    private static final Instant T0 = Instant.parse("2026-12-08T10:00:00Z");

    protected abstract EvaluationStorePort store();

    private static EvaluationSuite suite(boolean gate) {
        return new EvaluationSuite("greeting", List.of(
                new EvalCase("hello", Map.of("word", "hello"), Expectation.of("contains", "hello")),
                new EvalCase("order", Map.of(), Expectation.of("regex", "order #\\d+")),
                new EvalCase("exact", Map.of("a", "1", "b", "2"), Expectation.of("exact", "Bonjour"))), gate);
    }

    private static EvalRun run(String id, int version, Instant at) {
        return new EvalRun(id, "greeting", version, "echo", 0.5, List.of(
                new EvalCaseResult("hello", true, "Echo: hello", null, 42, new BigDecimal("0.000123"), 10, 4),
                new EvalCaseResult("order", false, null, "gateway returned 502: upstream", 7, null, null, null)), at);
    }

    @Test
    void aSavedSuiteRoundTrips() {
        store().saveSuite(suite(true));

        assertThat(store().findSuite("greeting")).contains(suite(true));
    }

    @Test
    void savingASuiteAgainReplacesIt() {
        store().saveSuite(suite(true));
        var replacement = new EvaluationSuite("greeting", List.of(
                new EvalCase("only", Map.of(), Expectation.of("exact", "x"))), false);

        store().saveSuite(replacement);

        assertThat(store().findSuite("greeting")).contains(replacement);
    }

    @Test
    void anUnknownPromptHasNoSuite() {
        assertThat(store().findSuite("nope")).isEmpty();
    }

    @Test
    void aSavedRunRoundTripsWithItsCostAndLatency() {
        EvalRun saved = run("8f1c2c1e-6a43-4a43-9a1e-1d2b3c4d5e6f", 2, T0);

        store().saveRun(saved);

        EvalRun found = store().findRun(saved.id()).orElseThrow();
        assertThat(found).usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(saved);
    }

    @Test
    void runsOfAVersionAreListedNewestFirst() {
        store().saveRun(run("11111111-1111-1111-1111-111111111111", 2, T0));
        store().saveRun(run("22222222-2222-2222-2222-222222222222", 2, T0.plusSeconds(60)));
        store().saveRun(run("33333333-3333-3333-3333-333333333333", 3, T0.plusSeconds(120)));

        assertThat(store().runs("greeting", 2)).extracting(EvalRun::id)
                .containsExactly("22222222-2222-2222-2222-222222222222", "11111111-1111-1111-1111-111111111111");
        assertThat(store().runs("other", 2)).isEmpty();
    }

    @Test
    void anUnknownRunIsNotFound() {
        assertThat(store().findRun("44444444-4444-4444-4444-444444444444")).isEmpty();
    }
}
