package com.aether.gateway.providers.anthropic.wire;

import com.aether.gateway.core.domain.Usage;

public record WireAnthropicUsage(Integer inputTokens, Integer outputTokens, Integer cacheCreationInputTokens, Integer cacheReadInputTokens) {

    public static final WireAnthropicUsage NONE = new WireAnthropicUsage(null, null, null, null);

    public WireAnthropicUsage overlaidWith(WireAnthropicUsage later) {
        return new WireAnthropicUsage(
                latest(inputTokens, later.inputTokens),
                latest(outputTokens, later.outputTokens),
                latest(cacheCreationInputTokens, later.cacheCreationInputTokens),
                latest(cacheReadInputTokens, later.cacheReadInputTokens));
    }

    public boolean isEmpty() {
        return equals(NONE);
    }

    public Usage toUsage() {
        return Usage.withCache(orZero(inputTokens), orZero(outputTokens), orZero(cacheCreationInputTokens), orZero(cacheReadInputTokens));
    }

    private static Integer latest(Integer earlier, Integer later) {
        return later != null ? later : earlier;
    }

    private static int orZero(Integer value) {
        return value == null ? 0 : value;
    }
}
