package com.aether.gateway.proxy.web;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Comparator;
import java.util.Map;
import java.util.function.UnaryOperator;

public class ToolArgumentsCanonicalizer implements UnaryOperator<String> {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public String apply(String argumentsJson) {
        try {
            return JSON.writeValueAsString(sorted(JSON.readTree(argumentsJson)));
        } catch (JacksonException e) {
            return argumentsJson.strip();
        }
    }

    private static JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            node.properties().stream()
                    .sorted(Map.Entry.comparingByKey(Comparator.naturalOrder()))
                    .forEach(entry -> result.set(entry.getKey(), sorted(entry.getValue())));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JsonNodeFactory.instance.arrayNode();
            node.values().forEach(element -> result.add(sorted(element)));
            return result;
        }
        return node;
    }
}
