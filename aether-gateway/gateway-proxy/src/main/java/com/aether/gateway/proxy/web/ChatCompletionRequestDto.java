package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code tools} and {@code toolChoice} are bound as raw JSON trees, not
 * typed DTOs: the gateway relays tool calling rather than executing it,
 * so their JSON-schema payloads are handed to the domain as opaque JSON
 * text, unchanged. {@code otherFields} is every field the gateway has no
 * use for, kept so that the caller can be told about it.
 */
public record ChatCompletionRequestDto(
        String model,
        List<ChatMessageDto> messages,
        Boolean stream,
        Double temperature,
        List<JsonNode> tools,
        Map<String, String> variables,
        JsonNode toolChoice,
        JsonNode thinking,
        String reasoningEffort,
        Integer maxTokens,
        Integer maxCompletionTokens,
        JsonNode stop,
        Double topP,
        Integer topK,
        Long seed,
        JsonNode responseFormat,
        Double frequencyPenalty,
        Double presencePenalty,
        JsonNode logitBias,
        Boolean parallelToolCalls,
        Map<String, JsonNode> otherFields) {

    public ChatCompletionRequestDto {
        otherFields = otherFields == null ? new LinkedHashMap<>() : new LinkedHashMap<>(otherFields);
    }

    /** What JSON is read with. It has no {@code otherFields}, so that a client's field of that name is one of them. */
    @JsonCreator
    ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables,
            JsonNode toolChoice, JsonNode thinking, String reasoningEffort,
            @JsonDeserialize(using = WholeNumberDeserializer.OfInteger.class) Integer maxTokens,
            @JsonDeserialize(using = WholeNumberDeserializer.OfInteger.class) Integer maxCompletionTokens,
            JsonNode stop, Double topP,
            @JsonDeserialize(using = WholeNumberDeserializer.OfInteger.class) Integer topK,
            @JsonDeserialize(using = WholeNumberDeserializer.OfLong.class) Long seed,
            JsonNode responseFormat, Double frequencyPenalty, Double presencePenalty, JsonNode logitBias, Boolean parallelToolCalls) {
        this(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort, maxTokens, maxCompletionTokens,
                stop, topP, topK, seed, responseFormat, frequencyPenalty, presencePenalty, logitBias, parallelToolCalls, null);
    }

    /** Only for Jackson, while it reads a request. */
    @JsonAnySetter
    private void addOtherField(String name, JsonNode value) {
        otherFields.put(name, value);
    }

    @Override
    @JsonAnyGetter
    public Map<String, JsonNode> otherFields() {
        return Collections.unmodifiableMap(otherFields);
    }

    public ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables,
            JsonNode toolChoice, JsonNode thinking, String reasoningEffort, Integer maxTokens, Integer maxCompletionTokens, JsonNode stop,
            Double topP, Integer topK, Long seed, JsonNode responseFormat) {
        this(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort, maxTokens, maxCompletionTokens,
                stop, topP, topK, seed, responseFormat, null, null, null, null, null);
    }

    public ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables,
            JsonNode toolChoice, JsonNode thinking, String reasoningEffort, Integer maxTokens, Integer maxCompletionTokens, JsonNode stop,
            Double topP, Integer topK, Long seed) {
        this(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort, maxTokens, maxCompletionTokens,
                stop, topP, topK, seed, null);
    }

    public ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables,
            JsonNode toolChoice, JsonNode thinking, String reasoningEffort) {
        this(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort, null, null, null, null, null, null, null);
    }

    public ChatCompletionRequestDto withMessages(List<ChatMessageDto> replacement) {
        return new ChatCompletionRequestDto(model, replacement, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort,
                maxTokens, maxCompletionTokens, stop, topP, topK, seed, responseFormat, frequencyPenalty, presencePenalty, logitBias,
                parallelToolCalls, otherFields);
    }

    public ChatCompletionRequestDto withParallelToolCalls(Boolean allowed) {
        return new ChatCompletionRequestDto(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort,
                maxTokens, maxCompletionTokens, stop, topP, topK, seed, responseFormat, frequencyPenalty, presencePenalty, logitBias,
                allowed, otherFields);
    }

    public ChatCompletionRequestDto withOtherFields(Map<String, JsonNode> fields) {
        return new ChatCompletionRequestDto(model, messages, stream, temperature, tools, variables, toolChoice, thinking, reasoningEffort,
                maxTokens, maxCompletionTokens, stop, topP, topK, seed, responseFormat, frequencyPenalty, presencePenalty, logitBias,
                parallelToolCalls, fields);
    }

    public ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables,
            JsonNode toolChoice) {
        this(model, messages, stream, temperature, tools, variables, toolChoice, null, null);
    }

    public ChatCompletionRequestDto(
            String model, List<ChatMessageDto> messages, Boolean stream, Double temperature, List<JsonNode> tools, Map<String, String> variables) {
        this(model, messages, stream, temperature, tools, variables, null);
    }
}
