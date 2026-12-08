package com.aether.gateway.proxy.eval;

import com.aether.gateway.core.domain.eval.CaseResponse;
import com.aether.gateway.core.port.EvaluationTargetPort;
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
public class LoopbackEvaluationTarget implements EvaluationTargetPort {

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

    private HttpRequest request(String promptName, int version, String model, Map<String, String> variables) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", false);
        body.put("variables", variables);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(gatewayBaseUrl.get() + "/v1/chat/completions"))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("X-Aether-Prompt", promptName + "@" + version)
                .header("X-Aether-No-Cache", "true")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (!evaluationApiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + evaluationApiKey);
        }
        return builder.build();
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
