package com.aether.gateway.mockprovider;

/**
 * Parsed form of the PRD section 14 control headers. {@code streamDelayMs}
 * and {@code truncateAt} are accepted from Phase 03 but stay inert until
 * Phase 04 wires streaming. {@code retryAfter} is the Retry-After header
 * an injected failure carries, sent exactly as it is written.
 */
public record MockControls(
        Long latencyMs,
        String failMode,
        Double failRate,
        Integer streamDelayMs,
        Integer truncateAt,
        Integer tokens,
        String retryAfter) {

    public MockControls(Long latencyMs, String failMode, Double failRate, Integer streamDelayMs, Integer truncateAt, Integer tokens) {
        this(latencyMs, failMode, failRate, streamDelayMs, truncateAt, tokens, null);
    }

    public static MockControls none() {
        return new MockControls(null, null, null, null, null, null);
    }
}
