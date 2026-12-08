package com.aether.gateway.core.domain.batch;

/**
 * Issue #26: a batch's results file in OpenAI's batch output format (one
 * JSON object per line), with the token usage summed across its lines.
 */
public record BatchResults(byte[] jsonl, long inputTokens, long outputTokens) {

    public BatchResults {
        jsonl = jsonl.clone();
    }

    @Override
    public byte[] jsonl() {
        return jsonl.clone();
    }
}
