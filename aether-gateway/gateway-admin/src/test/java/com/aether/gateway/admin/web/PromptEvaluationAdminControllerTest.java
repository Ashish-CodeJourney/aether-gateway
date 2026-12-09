package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.eval.CaseResponse;
import com.aether.gateway.core.domain.eval.JudgeVerdict;
import com.aether.gateway.core.port.EvaluationTargetPort;
import com.aether.gateway.core.port.JudgePort;
import com.aether.gateway.registry.inmemory.InMemoryEvaluationStore;
import com.aether.gateway.registry.inmemory.InMemoryPromptRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Set;

class PromptEvaluationAdminControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private static final String SUITE = """
            {"gate_required": %s, "cases": [
              {"name": "hello", "variables": {"word": "hello"}, "expect": {"type": "contains", "value": "hello"}},
              {"name": "bye", "variables": {"word": "bye"}, "expect": {"type": "regex", "value": "by+e"}}
            ]}
            """;

    /** Version 1 renders the word; version 2 is the deliberately broken one that drops it. */
    private static final EvaluationTargetPort ECHO_TEMPLATE = (prompt, version, model, variables) -> version == 1
            ? new CaseResponse.Answered("Echo: " + variables.get("word"), 25, new BigDecimal("0.0001"), 8, 3)
            : new CaseResponse.Answered("Echo: nothing", 30, null, 8, 3);

    private static final JudgePort STRICT_JUDGE = (judgeModel, rubric, output) ->
            new JudgeVerdict(output.contains("hello"), "graded by " + judgeModel, 10, new BigDecimal("0.0002"));

    private static WebTestClient client() {
        return client(null);
    }

    private static WebTestClient client(String defaultJudgeModel) {
        var registry = new InMemoryPromptRegistry(InstantSource.fixed(NOW));
        registry.createPrompt("greeting");
        registry.createVersion("greeting", List.of(new ChatMessage("user", "{{word}}")), Set.of("word"), null);
        registry.createVersion("greeting", List.of(new ChatMessage("user", "nothing")), Set.of(), null);
        var store = new InMemoryEvaluationStore();
        return WebTestClient.bindToController(
                new PromptEvaluationAdminController(registry, store, ECHO_TEMPLATE, STRICT_JUDGE, defaultJudgeModel,
                        InstantSource.fixed(NOW), Schedulers.immediate()),
                new PromptAdminController(registry, store, Schedulers.immediate())).build();
    }

    private static void putSuite(WebTestClient client, boolean gate) {
        client.put().uri("/admin/prompts/greeting/evaluation").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(SUITE.formatted(gate)).exchange().expectStatus().isOk();
    }

    private static WebTestClient.ResponseSpec evaluate(WebTestClient client, int version) {
        return client.post().uri("/admin/prompts/greeting/versions/" + version + "/evaluate").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"echo\"}").exchange();
    }

    private static WebTestClient.ResponseSpec promote(WebTestClient client, int version) {
        return client.put().uri("/admin/prompts/greeting/aliases/production").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"version\": " + version + "}").exchange();
    }

    @Test
    void aSavedSuiteCanBeReadBack() {
        WebTestClient client = client();
        putSuite(client, true);

        client.get().uri("/admin/prompts/greeting/evaluation").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.gate_required").isEqualTo(true)
                .jsonPath("$.cases[0].name").isEqualTo("hello")
                .jsonPath("$.cases[0].variables.word").isEqualTo("hello")
                .jsonPath("$.cases[1].expect.type").isEqualTo("regex")
                .jsonPath("$.cases[1].expect.value").isEqualTo("by+e");
    }

    @Test
    void aPromptWithoutASuiteHasNone() {
        client().get().uri("/admin/prompts/greeting/evaluation").exchange().expectStatus().isNotFound();
    }

    @Test
    void anInvalidExpectationIsRejected() {
        client().put().uri("/admin/prompts/greeting/evaluation").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"cases\": [{\"name\": \"x\", \"expect\": {\"type\": \"regex\", \"value\": \"(\"}}]}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_request");
    }

    @Test
    void evaluatingAGoodVersionPassesWithCostAndLatencyPerCase() {
        WebTestClient client = client();
        putSuite(client, false);

        evaluate(client, 1)
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.id").isNotEmpty()
                .jsonPath("$.prompt").isEqualTo("greeting")
                .jsonPath("$.version").isEqualTo(1)
                .jsonPath("$.model").isEqualTo("echo")
                .jsonPath("$.score").isEqualTo(1.0)
                .jsonPath("$.min_score").isEqualTo(1.0)
                .jsonPath("$.passed").isEqualTo(true)
                .jsonPath("$.created_at").isEqualTo("2026-12-08T10:00:00Z")
                .jsonPath("$.cases[0].name").isEqualTo("hello")
                .jsonPath("$.cases[0].passed").isEqualTo(true)
                .jsonPath("$.cases[0].output").isEqualTo("Echo: hello")
                .jsonPath("$.cases[0].latency_ms").isEqualTo(25)
                .jsonPath("$.cases[0].cost_usd").isEqualTo("0.0001")
                .jsonPath("$.cases[0].input_tokens").isEqualTo(8)
                .jsonPath("$.cases[0].output_tokens").isEqualTo(3);
    }

    @Test
    void evaluatingABrokenVersionFailsAndShowsWhy() {
        WebTestClient client = client();
        putSuite(client, false);

        evaluate(client, 2)
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.passed").isEqualTo(false)
                .jsonPath("$.score").isEqualTo(0.0)
                .jsonPath("$.cases[0].failure").isEqualTo("expected the output to contain \"hello\"");
    }

    @Test
    void theMinimumScoreCanBeLowered() {
        WebTestClient client = client();
        putSuite(client, false);

        client.post().uri("/admin/prompts/greeting/versions/2/evaluate").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"echo\", \"min_score\": 0}").exchange()
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.passed").isEqualTo(true);
    }

    @Test
    void storedRunsCanBeListedAndFetched() {
        WebTestClient client = client();
        putSuite(client, false);
        String id = new String(evaluate(client, 1).expectBody().jsonPath("$.id").isNotEmpty().returnResult().getResponseBody())
                .replaceAll("(?s).*\"id\":\"([^\"]+)\".*", "$1");

        client.get().uri("/admin/prompts/greeting/versions/1/evaluations").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(1).jsonPath("$[0].id").isEqualTo(id);
        client.get().uri("/admin/evaluations/" + id).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.cases.length()").isEqualTo(2);
        client.get().uri("/admin/evaluations/unknown").exchange().expectStatus().isNotFound();
    }

    @Test
    void evaluatingWithoutASuiteIsAConflict() {
        evaluate(client(), 1)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.title").isEqualTo("evaluation_cases_missing");
    }

    @Test
    void evaluatingAnUnknownVersionIsNotFound() {
        WebTestClient client = client();
        putSuite(client, false);

        evaluate(client, 9).expectStatus().isNotFound().expectBody().jsonPath("$.title").isEqualTo("prompt_not_found");
    }

    @Test
    void evaluatingWithoutAModelIsRejected() {
        WebTestClient client = client();
        putSuite(client, false);

        client.post().uri("/admin/prompts/greeting/versions/1/evaluate").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void withTheGateOnABrokenVersionCannotBePromoted() {
        WebTestClient client = client();
        putSuite(client, true);
        evaluate(client, 2).expectStatus().isCreated();

        promote(client, 2)
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.title").isEqualTo("evaluation_gate_failed")
                .jsonPath("$.detail").isEqualTo("the latest evaluation of version 2 of prompt greeting failed (score 0.00, minimum 1.00)");
    }

    @Test
    void withTheGateOnAnUnevaluatedVersionCannotBePromoted() {
        WebTestClient client = client();
        putSuite(client, true);

        promote(client, 1).expectStatus().isEqualTo(409);
    }

    @Test
    void withTheGateOnAPassingVersionCanBePromoted() {
        WebTestClient client = client();
        putSuite(client, true);
        evaluate(client, 1).expectStatus().isCreated();

        promote(client, 1).expectStatus().isOk();
    }

    @Test
    void withTheGateOffAnyVersionCanBePromoted() {
        WebTestClient client = client();
        putSuite(client, false);

        promote(client, 2).expectStatus().isOk();
    }

    private static final String JUDGE_SUITE = """
            {"cases": [{"name": "greets", "variables": {"word": "hello"}, "expect": {"type": "judge", "value": "Greets the user"}}]}
            """;

    private static void putJudgeSuite(WebTestClient client) {
        client.put().uri("/admin/prompts/greeting/evaluation").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(JUDGE_SUITE).exchange().expectStatus().isOk();
    }

    @Test
    void judgeCasesAreGradedByTheConfiguredJudgeModel() {
        WebTestClient client = client("grader");
        putJudgeSuite(client);

        evaluate(client, 1).expectStatus().isCreated().expectBody()
                .jsonPath("$.passed").isEqualTo(true)
                .jsonPath("$.cases[0].cost_usd").isEqualTo("0.0003")
                .jsonPath("$.cases[0].latency_ms").isEqualTo(35);
        evaluate(client, 2).expectStatus().isCreated().expectBody()
                .jsonPath("$.passed").isEqualTo(false)
                .jsonPath("$.cases[0].failure").isEqualTo("judge: graded by grader");
    }

    @Test
    void theRunCanNameItsOwnJudgeModel() {
        WebTestClient client = client("grader");
        putJudgeSuite(client);

        client.post().uri("/admin/prompts/greeting/versions/2/evaluate").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"echo\", \"judge_model\": \"other-grader\"}").exchange()
                .expectStatus().isCreated().expectBody()
                .jsonPath("$.cases[0].failure").isEqualTo("judge: graded by other-grader");
    }

    @Test
    void judgeCasesWithoutAnyJudgeModelAreRejected() {
        WebTestClient client = client(null);
        putJudgeSuite(client);

        evaluate(client, 1).expectStatus().isBadRequest().expectBody()
                .jsonPath("$.detail").value(detail -> org.assertj.core.api.Assertions.assertThat((String) detail).contains("judge model"));
    }

    @Test
    void aJsonSchemaSuiteIsSavedAndScored() {
        WebTestClient client = client();
        client.put().uri("/admin/prompts/greeting/evaluation").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"cases": [{"name": "json", "variables": {"word": "hello"},
                          "expect": {"type": "json_schema", "value": "{\\"type\\":\\"object\\"}"}}]}
                        """).exchange().expectStatus().isOk();

        evaluate(client, 1).expectStatus().isCreated().expectBody()
                .jsonPath("$.passed").isEqualTo(false)
                .jsonPath("$.cases[0].failure").value(f -> org.assertj.core.api.Assertions.assertThat((String) f).startsWith("output is not JSON"));
    }
}
