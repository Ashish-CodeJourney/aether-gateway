package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvalCommandTest {

    private static final String PASSING_RUN = """
            {"id":"run-1","prompt":"greeting","version":2,"model":"echo","min_score":1.0,"score":1.0,"passed":true,
             "created_at":"2026-12-08T10:00:00Z","cases":[
              {"name":"hello","passed":true,"output":"Echo: hello","failure":null,"latency_ms":25,"cost_usd":"0.0001","input_tokens":8,"output_tokens":3},
              {"name":"bye","passed":true,"output":"Echo: bye","failure":null,"latency_ms":30,"input_tokens":8,"output_tokens":3}]}
            """;

    private static final String FAILING_RUN = """
            {"id":"run-2","prompt":"greeting","version":3,"model":"echo","min_score":1.0,"score":0.5,"passed":false,
             "created_at":"2026-12-08T10:00:00Z","cases":[
              {"name":"hello","passed":true,"output":"Echo: hello","latency_ms":25,"cost_usd":"0.0001"},
              {"name":"bye","passed":false,"output":"Echo: nothing","failure":"expected the output to contain \\"bye\\"","latency_ms":30}]}
            """;

    @TempDir
    Path home;

    private Environment env(StubAdminServer server) {
        return new Environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home, home, false, d -> false);
    }

    @Test
    void runPostsTheEvaluationAndPrintsOneLinePerCase() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/prompts/greeting/versions/2/evaluate", 201, PASSING_RUN)) {
            CliRunner.Result result = CliRunner.run(env(server), "eval", "run", "greeting", "2", "--model", "echo");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("""
                    hello\tpass\t25\t0.0001\t
                    bye\tpass\t30\t\t
                    """);
            assertThat(result.stderr()).contains("greeting@2 passed: score 1.0 (min 1.0), run run-1");
            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::body)
                    .isEqualTo("{\"model\":\"echo\"}");
        }
    }

    @Test
    void runSendsTheMinimumScoreAndJudgeModelWhenGiven() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/prompts/greeting/versions/2/evaluate", 201, PASSING_RUN)) {
            CliRunner.run(env(server), "eval", "run", "greeting", "2", "--model", "echo", "--min-score", "0.8", "--judge-model", "grader");

            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::body)
                    .isEqualTo("{\"model\":\"echo\",\"min_score\":0.8,\"judge_model\":\"grader\"}");
        }
    }

    @Test
    void aFailingRunExitsNonZeroAndShowsWhyEachCaseFailed() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/prompts/greeting/versions/3/evaluate", 201, FAILING_RUN)) {
            CliRunner.Result result = CliRunner.run(env(server), "eval", "run", "greeting", "3", "--model", "echo");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stdout()).contains("bye\tfail\t30\t\texpected the output to contain \"bye\"");
            assertThat(result.stderr()).contains("greeting@3 failed: score 0.5 (min 1.0), run run-2");
        }
    }

    @Test
    void runAsJsonReturnsTheStoredRun() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/prompts/greeting/versions/2/evaluate", 201, PASSING_RUN)) {
            CliRunner.Result result = CliRunner.run(env(server), "eval", "run", "greeting", "2", "--model", "echo", "--json");

            assertThat(result.stdout()).startsWith("{\"ok\":true,\"data\":{\"id\":\"run-1\"");
        }
    }

    @Test
    void showFetchesAStoredRun() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/evaluations/run-2", 200, FAILING_RUN)) {
            CliRunner.Result result = CliRunner.run(env(server), "eval", "show", "run-2");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stdout()).contains("hello\tpass\t25\t0.0001\t");
        }
    }
}
