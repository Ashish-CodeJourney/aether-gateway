package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record StreamChunkResponseDto(
        String id,
        String object,
        long created,
        String model,
        List<StreamChoiceDto> choices,
        @JsonInclude(JsonInclude.Include.NON_NULL) UsageDto usage) {

    public StreamChunkResponseDto(String id, String object, long created, String model, List<StreamChoiceDto> choices) {
        this(id, object, created, model, choices, null);
    }
}
