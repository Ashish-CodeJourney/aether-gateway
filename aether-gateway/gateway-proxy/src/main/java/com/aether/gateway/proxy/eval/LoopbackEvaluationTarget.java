package com.aether.gateway.proxy.eval;

import com.aether.gateway.core.domain.eval.CaseResponse;
import com.aether.gateway.core.domain.eval.JudgeVerdict;
import com.aether.gateway.core.port.EvaluationTargetPort;
import com.aether.gateway.core.port.JudgePort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Issue #30 (ADR-018): sends each evaluation case to this gateway's own
 * {@code /v1/chat/completions} with {@code X-Aether-Prompt: name@version},
 * so a case takes exactly the path a client request takes - routing,
 * failover, quotas, PII screening, cost accounting and the request log -
 * and is billed to the configured evaluation key. The semantic cache is
 * bypassed so a cached answer can never pass a case for a new version.
 */
public class LoopbackEvaluationTarget implements EvaluationTargetPort, JudgePort {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofMinutes(2);

    private final Supplier<String> gatewayBaseUrl;
    private final String evaluationApiKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public LoopbackEvaluationTarget(Supplier<String> gatewayBaseUrl, String evaluationApiKey) {
        this.gatewayBaseUrl = gatewayBaseUrl;
        this.evaluationApiKey = evaluationApiKey == null ? "" : evaluationApiKey;
    }

    @Override
    public CaseResponse complete(String promptName, int version, String model, Map<String, String> variables) {
        long start = System.nanoTime();
        try {
            HttpResponse<String> response = http.send(request(promptName, version, model, variables), HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            JsonNode body = JSON.readTree(response.body());
            if (response.statusCode() / 100 != 2) {
                return new CaseResponse.Failed(response.statusCode(), problem(body), latencyMs);
            }
            JsonNode usage = body.path("usage");
            return new CaseResponse.Answered(
                    body.path("choices").path(0).path("message").path("content").asString(null),
                    latencyMs,
                    response.headers().firstValue("X-Aether-Cost-USD").map(BigDecimal::new).orElse(null),
                    usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0));
        } catch (IOException | RuntimeException e) {
            return new CaseResponse.Failed(0, "gateway unreachable: " + e.getMessage(), (System.nanoTime() - start) / 1_000_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CaseResponse.Failed(0, "interrupted", (System.nanoTime() - start) / 1_000_000);
        }
    }

    private static final String JUDGE_INSTRUCTIONS = """
            You grade the output of another AI model against a rubric. \
            Reply with PASS or FAIL on the first line, then one sentence giving the reason.""";

    /** Issue #30: asks the judge route, through this gateway, whether the output satisfies the rubric. */
    @Override
    public JudgeVerdict judge(String judgeModel, String rubric, String output) {
        long start = System.nanoTime();
        try {
            HttpResponse<String> response = http.send(judgeRequest(judgeModel, rubric, output), HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            JsonNode body = JSON.readTree(response.body());
            if (response.statusCode() / 100 != 2) {
                return new JudgeVerdict(false, "judge call returned " + response.statusCode() + ": " + problem(body), latencyMs, null);
            }
            BigDecimal cost = response.headers().firstValue("X-Aether-Cost-USD").map(BigDecimal::new).orElse(null);
            return verdict(body.path("choices").path(0).path("message").path("content").asString(""), latencyMs, cost);
        } catch (IOException | RuntimeException e) {
            return new JudgeVerdict(false, "judge unreachable: " + e.getMessage(), (System.nanoTime() - start) / 1_000_000, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new JudgeVerdict(false, "interrupted", (System.nanoTime() - start) / 1_000_000, null);
        }
    }

    private static JudgeVerdict verdict(String reply, long latencyMs, BigDecimal cost) {
        String trimmed = reply.strip();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        boolean passed = upper.startsWith("PASS");
        if (!passed && !upper.startsWith("FAIL")) {
            return new JudgeVerdict(false, "the judge did not answer PASS or FAIL: " + trimmed, latencyMs, cost);
        }
        String reason = trimmed.substring(4).replaceFirst("^[\\s:.\\-]+", "").strip();
        return new JudgeVerdict(passed, reason.isEmpty() ? (passed ? "passed" : "failed") : reason, latencyMs, cost);
    }

    private HttpRequest judgeRequest(String judgeModel, String rubric, String output) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", judgeModel);
        body.put("stream", false);
        body.put("temperature", 0);
        body.put("messages", List.of(
                Map.of("role", "system", "content", JUDGE_INSTRUCTIONS),
                Map.of("role", "user", "content", "Rubric:\n" + rubric + "\n\nOutput:\n" + (output == null ? "" : output))));
        return post(body).build();
    }

    private HttpRequest.Builder post(Map<String, Object> body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(gatewayBaseUrl.get() + "/v1/chat/completions"))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("X-Aether-No-Cache", "true")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (!evaluationApiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + evaluationApiKey);
        }
        return builder;
    }

    private HttpRequest request(String promptName, int version, String model, Map<String, String> variables) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", false);
        body.put("variables", variables);
        return post(body).header("X-Aether-Prompt", promptName + "@" + version).build();
    }

    private static String problem(JsonNode body) {
        String title = body.path("title").asString("");
        String detail = body.path("detail").asString("");
        if (title.isEmpty()) {
            title = body.path("error").path("code").asString(body.path("error").path("type").asString("error"));
            detail = body.path("error").path("message").asString(detail);
        }
        return detail.isEmpty() ? title : title + ": " + detail;
    }
}
