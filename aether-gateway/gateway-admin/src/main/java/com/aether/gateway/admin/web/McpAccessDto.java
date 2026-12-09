package com.aether.gateway.admin.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpAccessDto(
        Map<String, List<String>> servers,
        @JsonProperty("tool_calls_per_minute") Integer toolCallsPerMinute) {
}
