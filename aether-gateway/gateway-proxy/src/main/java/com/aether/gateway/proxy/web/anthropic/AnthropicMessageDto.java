package com.aether.gateway.proxy.web.anthropic;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AnthropicMessageDto(
        String id,
        String type,
        String role,
        String model,
        List<AnthropicContentBlockDto> content,
        String stopReason,
        String stopSequence,
        AnthropicUsageDto usage) {
}
