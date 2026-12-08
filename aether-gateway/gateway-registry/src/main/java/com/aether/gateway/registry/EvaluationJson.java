package com.aether.gateway.registry;

import com.aether.gateway.core.domain.eval.EvalCase;
import com.aether.gateway.core.domain.eval.EvalCaseResult;
import com.aether.gateway.core.domain.eval.Expectation;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Issue #30: the JSON column shapes for evaluation cases and case results, shared by every store. */
public final class EvaluationJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record StoredCase(String name, Map<String, String> variables, String type, String value) {
    }

    private record StoredResult(String caseName, boolean passed, String output, String failure, long latencyMs,
                                String costUsd, Integer inputTokens, Integer outputTokens) {
    }

    private EvaluationJson() {
    }

    public static String casesToJson(List<EvalCase> cases) {
        return JSON.writeValueAsString(cases.stream()
                .map(c -> new StoredCase(c.name(), c.variables(), c.expectation().type(), c.expectation().value()))
                .toList());
    }

    public static List<EvalCase> casesFromJson(String json) {
        return JSON.readValue(json, new TypeReference<List<StoredCase>>() { }).stream()
                .map(c -> new EvalCase(c.name(), c.variables(), Expectation.of(c.type(), c.value())))
                .toList();
    }

    public static String resultsToJson(List<EvalCaseResult> results) {
        return JSON.writeValueAsString(results.stream()
                .map(r -> new StoredResult(r.caseName(), r.passed(), r.output(), r.failure(), r.latencyMs(),
                        r.costUsd() == null ? null : r.costUsd().toPlainString(), r.inputTokens(), r.outputTokens()))
                .toList());
    }

    public static List<EvalCaseResult> resultsFromJson(String json) {
        return JSON.readValue(json, new TypeReference<List<StoredResult>>() { }).stream()
                .map(r -> new EvalCaseResult(r.caseName(), r.passed(), r.output(), r.failure(), r.latencyMs(),
                        r.costUsd() == null ? null : new BigDecimal(r.costUsd()), r.inputTokens(), r.outputTokens()))
                .toList();
    }
}
