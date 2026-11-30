package com.aether.gateway.core.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

public final class GenAiAttributes {

    private GenAiAttributes() {
    }

    public static Map<String, Object> forOperation(GenAiOperation op, boolean captureContent) {
        var attributes = new LinkedHashMap<String, Object>();
        attributes.put("gen_ai.operation.name", op.operationName());
        putIfPresent(attributes, "gen_ai.provider.name", op.providerName());
        putIfPresent(attributes, "gen_ai.system", op.providerName());
        attributes.put("gen_ai.request.model", op.requestModel());
        putIfPresent(attributes, "gen_ai.response.model", op.responseModel());
        attributes.put("gen_ai.usage.input_tokens", op.inputTokens());
        attributes.put("gen_ai.usage.output_tokens", op.outputTokens());
        putIfPresent(attributes, "gen_ai.response.finish_reasons", op.finishReasons());
        putIfPresent(attributes, "gen_ai.request.temperature", op.temperature());
        putIfPresent(attributes, "gen_ai.request.max_tokens", op.maxTokens() == null ? null : op.maxTokens().longValue());
        attributes.put("aether.cost_usd", op.costUsd().doubleValue());
        attributes.put("aether.cache.status", op.cacheStatus());
        attributes.put("aether.failover.attempt_count", (long) op.attemptCount());
        putIfPresent(attributes, "aether.failover.chain", op.failoverChain());
        attributes.put("aether.status", op.status());
        if (captureContent) {
            putIfPresent(attributes, "gen_ai.input.messages", op.inputContent());
            putIfPresent(attributes, "gen_ai.output.messages", op.outputContent());
        }
        return Map.copyOf(attributes);
    }

    public static List<Map<String, Object>> forAttempts(GenAiOperation op) {
        List<String> chain = op.failoverChain();
        return IntStream.range(0, chain.size())
                .mapToObj(i -> attempt(op, chain.get(i), i + 1, attemptOutcome(op, i == chain.size() - 1)))
                .toList();
    }

    private static Map<String, Object> attempt(GenAiOperation op, String provider, int number, String outcome) {
        return Map.of(
                "gen_ai.operation.name", op.operationName(),
                "gen_ai.provider.name", provider,
                "gen_ai.system", provider,
                "gen_ai.request.model", op.requestModel(),
                "aether.failover.attempt", (long) number,
                "aether.attempt.outcome", outcome);
    }

    private static String attemptOutcome(GenAiOperation op, boolean last) {
        if (!last) {
            return "failed_over";
        }
        return op.succeeded() ? "served" : "failed";
    }

    private static void putIfPresent(Map<String, Object> attributes, String key, Object value) {
        if (value == null || value instanceof Collection<?> c && c.isEmpty()) {
            return;
        }
        attributes.put(key, value);
    }
}
