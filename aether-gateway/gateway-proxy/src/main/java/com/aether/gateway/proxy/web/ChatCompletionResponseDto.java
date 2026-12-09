package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record ChatCompletionResponseDto(
        String id,
        String object,
        long created,
        String model,
        List<ChoiceDto> choices,
        UsageDto usage,
        @JsonInclude(JsonInclude.Include.NON_NULL) AetherReceiptDto aether) {

    public ChatCompletionResponseDto(String id, String object, long created, String model, List<ChoiceDto> choices, UsageDto usage) {
        this(id, object, created, model, choices, usage, null);
    }

    public ChatCompletionResponseDto withReceipt(String signedReceiptJson) {
        return new ChatCompletionResponseDto(id, object, created, model, choices, usage, new AetherReceiptDto(signedReceiptJson));
    }
}
