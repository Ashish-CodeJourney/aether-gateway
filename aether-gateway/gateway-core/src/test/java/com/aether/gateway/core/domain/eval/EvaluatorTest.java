package com.aether.gateway.core.domain.eval;

import com.aether.gateway.core.port.EvaluationTargetPort;
import com.aether.gateway.core.port.JudgePort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvaluatorTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private static final EvaluationTargetPort ECHO = (prompt, version, model, variables) ->
            new CaseResponse.Answered("Echo: " + variables.get("word"), 40, new BigDecimal("0.0002"), 10, 5);

    private static EvalCase contains(String name, String word) {
        return new EvalCase(name, Map.of("word", word), Expectation.of("contains", word));
    }

    private static EvalRun run(List<EvalCase> cases, EvaluationTargetPort target, double minScore) {
        return Evaluator.run(new EvalRunRequest("greeting", 2, "echo", minScore), cases, target, "run-1", NOW);
    }

    @Test
    void aRunScoresEveryCaseAndRecordsCostAndLatency() {
        EvalRun run = run(List.of(contains("hello", "hello"), contains("bye", "bye")), ECHO, 1.0);

        assertThat(run.id()).isEqualTo("run-1");
        assertThat(run.promptName()).isEqualTo("greeting");
        assertThat(run.version()).isEqualTo(2);
        assertThat(run.model()).isEqualTo("echo");
        assertThat(run.minScore()).isEqualTo(1.0);
        assertThat(run.createdAt()).isEqualTo(NOW);
        assertThat(run.score()).isEqualTo(1.0);
        assertThat(run.passed()).isTrue();
        assertThat(run.results()).extracting(EvalCaseResult::caseName).containsExactly("hello", "bye");
        EvalCaseResult first = run.results().getFirst();
        assertThat(first.passed()).isTrue();
        assertThat(first.output()).isEqualTo("Echo: hello");
        assertThat(first.latencyMs()).isEqualTo(40);
        assertThat(first.costUsd()).isEqualByComparingTo("0.0002");
        assertThat(first.inputTokens()).isEqualTo(10);
        assertThat(first.outputTokens()).isEqualTo(5);
        assertThat(first.failure()).isNull();
    }

    @Test
    void aBrokenVersionFailsTheRun() {
        EvaluationTargetPort broken = (prompt, version, model, variables) ->
                new CaseResponse.Answered("I forgot the variable", 30, null, 4, 4);

        EvalRun run = run(List.of(contains("hello", "hello"), contains("bye", "bye")), broken, 1.0);

        assertThat(run.score()).isZero();
        assertThat(run.passed()).isFalse();
        assertThat(run.results().getFirst().failure()).contains("contain \"hello\"");
    }

    @Test
    void theRunPassesWhenTheScoreReachesTheMinimum() {
        EvaluationTargetPort halfRight = (prompt, version, model, variables) ->
                new CaseResponse.Answered("hello", 1, null, 1, 1);

        EvalRun run = run(List.of(contains("hello", "hello"), contains("bye", "bye")), halfRight, 0.5);

        assertThat(run.score()).isEqualTo(0.5);
        assertThat(run.passed()).isTrue();
    }

    @Test
    void theRunFailsWhenTheScoreIsBelowTheMinimum() {
        EvaluationTargetPort halfRight = (prompt, version, model, variables) ->
                new CaseResponse.Answered("hello", 1, null, 1, 1);

        EvalRun run = run(List.of(contains("hello", "hello"), contains("bye", "bye")), halfRight, 0.75);

        assertThat(run.passed()).isFalse();
    }

    @Test
    void aGatewayErrorFailsTheCaseWithTheReason() {
        EvaluationTargetPort failing = (prompt, version, model, variables) ->
                new CaseResponse.Failed(400, "prompt_variable_validation_failed", 3);

        EvalRun run = run(List.of(contains("hello", "hello")), failing, 1.0);

        EvalCaseResult result = run.results().getFirst();
        assertThat(result.passed()).isFalse();
        assertThat(result.output()).isNull();
        assertThat(result.failure()).isEqualTo("gateway returned 400: prompt_variable_validation_failed");
        assertThat(result.latencyMs()).isEqualTo(3);
        assertThat(result.costUsd()).isNull();
    }

    @Test
    void theTargetReceivesThePromptVersionModelAndCaseVariables() {
        List<String> seen = new ArrayList<>();
        EvaluationTargetPort recording = (prompt, version, model, variables) -> {
            seen.add(prompt + "@" + version + " via " + model + " " + variables);
            return new CaseResponse.Answered("x", 0, null, 0, 0);
        };

        run(List.of(contains("hello", "hello")), recording, 1.0);

        assertThat(seen).containsExactly("greeting@2 via echo {word=hello}");
    }

    @Test
    void aRunNeedsAtLeastOneCase() {
        assertThatThrownBy(() -> run(List.of(), ECHO, 1.0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMinimumScoreMustBeBetweenZeroAndOne() {
        assertThatThrownBy(() -> new EvalRunRequest("p", 1, "m", 1.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalRunRequest("p", 1, "m", -0.1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRunNeedsAModel() {
        assertThatThrownBy(() -> new EvalRunRequest("p", 1, " ", 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalRunRequest("p", 1, null, 1.0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static EvalCase judged(String name, String rubric) {
        return new EvalCase(name, Map.of("word", "hello"), Expectation.of("judge", rubric));
    }

    private static EvalRun judgedRun(EvalCase evalCase, String judgeModel, JudgePort judge) {
        return Evaluator.run(new EvalRunRequest("greeting", 2, "echo", 1.0, judgeModel), List.of(evalCase), ECHO, judge, "run-1", NOW);
    }

    @Test
    void aJudgeCaseIsScoredByTheJudgeModelWithTheRubricAndTheOutput() {
        List<String> seen = new ArrayList<>();
        JudgePort judge = (model, rubric, output) -> {
            seen.add(model + " | " + rubric + " | " + output);
            return new JudgeVerdict(true, "polite enough", 60, new BigDecimal("0.0001"));
        };

        EvalRun run = judgedRun(judged("polite", "Greets the user"), "grader", judge);

        assertThat(seen).containsExactly("grader | Greets the user | Echo: hello");
        EvalCaseResult result = run.results().getFirst();
        assertThat(result.passed()).isTrue();
        assertThat(result.failure()).isNull();
        assertThat(result.output()).isEqualTo("Echo: hello");
    }

    @Test
    void aJudgeCaseCostAndLatencyIncludeTheJudgeCall() {
        JudgePort judge = (model, rubric, output) -> new JudgeVerdict(true, "ok", 60, new BigDecimal("0.0001"));

        EvalCaseResult result = judgedRun(judged("polite", "Greets"), "grader", judge).results().getFirst();

        assertThat(result.latencyMs()).isEqualTo(100);
        assertThat(result.costUsd()).isEqualByComparingTo("0.0003");
        assertThat(result.inputTokens()).isEqualTo(10);
    }

    @Test
    void aJudgeCaseWithAnUnpricedJudgeKeepsTheCaseCost() {
        JudgePort judge = (model, rubric, output) -> new JudgeVerdict(true, "ok", 0, null);

        assertThat(judgedRun(judged("polite", "Greets"), "grader", judge).results().getFirst().costUsd()).isEqualByComparingTo("0.0002");
    }

    @Test
    void aRejectingJudgeFailsTheCaseWithItsReason() {
        JudgePort judge = (model, rubric, output) -> new JudgeVerdict(false, "the reply is rude", 5, null);

        EvalRun run = judgedRun(judged("polite", "Is polite"), "grader", judge);

        assertThat(run.passed()).isFalse();
        assertThat(run.results().getFirst().failure()).isEqualTo("judge: the reply is rude");
    }

    @Test
    void aJudgeCaseFailsWhenNoJudgeModelIsConfigured() {
        JudgePort judge = (model, rubric, output) -> {
            throw new AssertionError("the judge must not be called");
        };

        EvalRun run = judgedRun(judged("polite", "Is polite"), null, judge);

        assertThat(run.results().getFirst().failure()).contains("no judge model configured");
    }

    @Test
    void aJudgeIsNotCalledWhenTheGatewayFailedTheCase() {
        JudgePort judge = (model, rubric, output) -> {
            throw new AssertionError("the judge must not be called");
        };
        EvaluationTargetPort failing = (prompt, version, model, variables) -> new CaseResponse.Failed(500, "boom", 3);

        EvalRun run = Evaluator.run(new EvalRunRequest("greeting", 2, "echo", 1.0, "grader"),
                List.of(judged("polite", "Is polite")), failing, judge, "run-1", NOW);

        assertThat(run.results().getFirst().failure()).isEqualTo("gateway returned 500: boom");
    }
}
