package com.aether.gateway.core.domain.eval;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PromotionGateTest {

    private static EvaluationSuite suite(boolean gate) {
        return new EvaluationSuite("greeting", List.of(), gate);
    }

    private static EvalRun runOf(boolean passed) {
        var result = new EvalCaseResult("c", passed, "out", passed ? null : "nope", 1, null, 1, 1);
        return new EvalRun("r", "greeting", 2, "echo", 1.0, List.of(result), Instant.EPOCH);
    }

    @Test
    void withoutASuiteOrWithTheGateOffPromotionIsAllowed() {
        assertThat(PromotionGate.refusal(Optional.empty(), Optional.empty(), 2)).isEmpty();
        assertThat(PromotionGate.refusal(Optional.of(suite(false)), Optional.empty(), 2)).isEmpty();
    }

    @Test
    void withTheGateOnAVersionThatWasNeverEvaluatedIsRefused() {
        assertThat(PromotionGate.refusal(Optional.of(suite(true)), Optional.empty(), 2))
                .contains("version 2 of prompt greeting has no evaluation run; run one before promoting it");
    }

    @Test
    void withTheGateOnTheLatestRunMustHavePassed() {
        assertThat(PromotionGate.refusal(Optional.of(suite(true)), Optional.of(runOf(false)), 2))
                .contains("the latest evaluation of version 2 of prompt greeting failed (score 0.00, minimum 1.00)");
        assertThat(PromotionGate.refusal(Optional.of(suite(true)), Optional.of(runOf(true)), 2)).isEmpty();
    }
}
