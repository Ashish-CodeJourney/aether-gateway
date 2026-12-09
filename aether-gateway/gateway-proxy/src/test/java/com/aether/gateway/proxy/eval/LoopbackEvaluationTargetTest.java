package com.aether.gateway.proxy.eval;

import com.aether.gateway.core.domain.eval.CaseResponse;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class LoopbackEvaluationTargetTest {

    private record Seen(String path, Headers headers, String body) {
    }

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String gatewayAnswering(int status, String body, Map<String, String> headers) {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            seen.add(new Seen(exchange.getRequestURI().getPath(), exchange.getRequestHeaders(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            headers.forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static final String COMPLETION = """
            {"id":"x","object":"chat.completion","model":"echo-1",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Echo: hello"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}
            """;

    @Test
    void sendsTheCaseAsAPromptReferencedChatCompletion() {
        String base = gatewayAnswering(200, COMPLETION, Map.of());

        new LoopbackEvaluationTarget(() -> base, "").complete("greeting", 2, "echo", Map.of("word", "hello"));

        Seen request = seen.getFirst();
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.headers().getFirst("X-aether-prompt")).isEqualTo("greeting@2");
        assertThat(request.headers().getFirst("X-aether-no-cache")).isEqualTo("true");
        assertThat(request.headers()).doesNotContainKey("Authorization");
        assertThat(request.body()).contains("\"model\":\"echo\"").contains("\"stream\":false").contains("\"variables\":{\"word\":\"hello\"}");
    }

    @Test
    void sendsTheEvaluationKeyWhenOneIsConfigured() {
        String base = gatewayAnswering(200, COMPLETION, Map.of());

        new LoopbackEvaluationTarget(() -> base, "sk-eval").complete("greeting", 2, "echo", Map.of());

        assertThat(seen.getFirst().headers().getFirst("Authorization")).isEqualTo("Bearer sk-eval");
    }

    @Test
    void readsTheOutputTokensAndCost() {
        String base = gatewayAnswering(200, COMPLETION, Map.of("X-Aether-Cost-USD", "0.000042"));

        CaseResponse response = new LoopbackEvaluationTarget(() -> base, "").complete("greeting", 2, "echo", Map.of());

        assertThat(response).isInstanceOfSatisfying(CaseResponse.Answered.class, answered -> {
            assertThat(answered.output()).isEqualTo("Echo: hello");
            assertThat(answered.inputTokens()).isEqualTo(7);
            assertThat(answered.outputTokens()).isEqualTo(3);
            assertThat(answered.costUsd()).isEqualByComparingTo("0.000042");
            assertThat(answered.latencyMs()).isGreaterThanOrEqualTo(0);
        });
    }

    @Test
    void anUnpricedModelHasNoCost() {
        String base = gatewayAnswering(200, COMPLETION, Map.of());

        CaseResponse response = new LoopbackEvaluationTarget(() -> base, "").complete("greeting", 2, "echo", Map.of());

        assertThat(((CaseResponse.Answered) response).costUsd()).isNull();
    }

    @Test
    void aGatewayErrorBecomesAFailedCaseWithItsCode() {
        String base = gatewayAnswering(400, """
                {"type":"https://aether.dev/problems/prompt_variable_validation_failed","title":"prompt_variable_validation_failed","status":400,"detail":"missing word"}
                """, Map.of());

        CaseResponse response = new LoopbackEvaluationTarget(() -> base, "").complete("greeting", 2, "echo", Map.of());

        assertThat(response).isInstanceOfSatisfying(CaseResponse.Failed.class, failed -> {
            assertThat(failed.status()).isEqualTo(400);
            assertThat(failed.detail()).isEqualTo("prompt_variable_validation_failed: missing word");
        });
    }

    @Test
    void anUnreachableGatewayBecomesAFailedCase() {
        String base = gatewayAnswering(200, COMPLETION, Map.of());
        server.stop(0);

        CaseResponse response = new LoopbackEvaluationTarget(() -> base, "").complete("greeting", 2, "echo", Map.of());

        assertThat(response).isInstanceOfSatisfying(CaseResponse.Failed.class, failed -> assertThat(failed.status()).isZero());
    }

    private static String judgeReply(String content) {
        return """
                {"id":"j","object":"chat.completion","model":"grader",
                 "choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":50,"completion_tokens":4,"total_tokens":54}}
                """.formatted(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(content));
    }

    @Test
    void theJudgeIsAskedThroughTheGatewayWithTheJudgeModelRubricAndOutput() {
        String base = gatewayAnswering(200, judgeReply("PASS\nIt greets the user."), Map.of());

        new LoopbackEvaluationTarget(() -> base, "sk-eval").judge("grader", "Greets the user", "Echo: hello");

        Seen request = seen.getFirst();
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.headers()).doesNotContainKey("X-aether-prompt");
        assertThat(request.headers().getFirst("X-aether-no-cache")).isEqualTo("true");
        assertThat(request.headers().getFirst("Authorization")).isEqualTo("Bearer sk-eval");
        assertThat(request.body()).contains("\"model\":\"grader\"").contains("Greets the user").contains("Echo: hello")
                .contains("\"temperature\":0");
    }

    @Test
    void aPassingJudgeReplyPassesWithItsReasonAndCost() {
        String base = gatewayAnswering(200, judgeReply("PASS\nIt greets the user."), Map.of("X-Aether-Cost-USD", "0.0005"));

        var verdict = new LoopbackEvaluationTarget(() -> base, "").judge("grader", "Greets", "hi");

        assertThat(verdict.passed()).isTrue();
        assertThat(verdict.reason()).isEqualTo("It greets the user.");
        assertThat(verdict.costUsd()).isEqualByComparingTo("0.0005");
    }

    @Test
    void aFailingJudgeReplyFailsWithItsReason() {
        String base = gatewayAnswering(200, judgeReply("fail: the reply never greets"), Map.of());

        var verdict = new LoopbackEvaluationTarget(() -> base, "").judge("grader", "Greets", "hi");

        assertThat(verdict.passed()).isFalse();
        assertThat(verdict.reason()).isEqualTo("the reply never greets");
    }

    @Test
    void anUnclearJudgeReplyFails() {
        String base = gatewayAnswering(200, judgeReply("Maybe?"), Map.of());

        var verdict = new LoopbackEvaluationTarget(() -> base, "").judge("grader", "Greets", "hi");

        assertThat(verdict.passed()).isFalse();
        assertThat(verdict.reason()).contains("did not answer PASS or FAIL").contains("Maybe?");
    }

    @Test
    void aJudgeCallErrorFailsTheVerdict() {
        String base = gatewayAnswering(404, """
                {"error":{"code":"model_not_found","message":"no route grader"}}
                """, Map.of());

        var verdict = new LoopbackEvaluationTarget(() -> base, "").judge("grader", "Greets", "hi");

        assertThat(verdict.passed()).isFalse();
        assertThat(verdict.reason()).isEqualTo("judge call returned 404: model_not_found: no route grader");
    }
}
