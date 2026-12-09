package com.aether.gateway.core.domain.batch;

import java.util.List;

/**
 * Issue #26: a batch's results with the token usage summed across its
 * lines. A provider that speaks OpenAI's batch format returns its output
 * file as {@code jsonl}; any other provider returns one
 * {@link BatchOutcome} per line in {@code outcomes}, and the gateway
 * writes them out in OpenAI's batch output format.
 */
public record BatchResults(byte[] jsonl, long inputTokens, long outputTokens, List<BatchOutcome> outcomes) {

    public BatchResults {
        jsonl = jsonl.clone();
        outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
    }

    public BatchResults(byte[] jsonl, long inputTokens, long outputTokens) {
        this(jsonl, inputTokens, outputTokens, List.of());
    }

    public static BatchResults of(List<BatchOutcome> outcomes) {
        long input = outcomes.stream().filter(BatchOutcome::succeeded)
                .mapToLong(outcome -> outcome.response().usage() == null ? 0 : outcome.response().usage().promptTokens()).sum();
        long output = outcomes.stream().filter(BatchOutcome::succeeded)
                .mapToLong(outcome -> outcome.response().usage() == null ? 0 : outcome.response().usage().completionTokens()).sum();
        return new BatchResults(new byte[0], input, output, outcomes);
    }

    @Override
    public byte[] jsonl() {
        return jsonl.clone();
    }

    public boolean translated() {
        return !outcomes.isEmpty();
    }
}
