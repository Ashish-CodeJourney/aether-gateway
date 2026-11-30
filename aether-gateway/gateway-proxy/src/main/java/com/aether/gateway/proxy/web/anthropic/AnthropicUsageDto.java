package com.aether.gateway.proxy.web.anthropic;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AnthropicUsageDto(int inputTokens, int outputTokens) {
}
