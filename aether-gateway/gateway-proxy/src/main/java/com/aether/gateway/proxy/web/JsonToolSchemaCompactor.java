package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.optimise.ToolSchemaCompactor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * Issue #113: removes {@code description} and {@code examples} annotations
 * from a tool's parameter schema. Only schema nodes are walked, so a
 * parameter that happens to be named {@code description} survives, and
 * every structural keyword (types, required, enum, ...) is kept, so the
 * provider validates tool calls exactly as before. The tool's own name and
 * description stay: the model needs them to choose the tool.
 */
public final class JsonToolSchemaCompactor implements ToolSchemaCompactor {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> ANNOTATIONS = List.of("description", "examples");
    private static final List<String> SCHEMA_MAPS = List.of("properties", "patternProperties", "$defs", "definitions", "dependentSchemas");
    private static final List<String> SCHEMA_LISTS = List.of("anyOf", "oneOf", "allOf", "prefixItems");
    private static final List<String> SCHEMA_VALUES = List.of("items", "additionalProperties", "not", "if", "then", "else", "contains");

    @Override
    public String compact(String toolJson) {
        try {
            JsonNode tool = JSON.readTree(toolJson);
            JsonNode parameters = tool.path("function").path("parameters");
            if (!parameters.isObject()) {
                return toolJson;
            }
            stripSchema((ObjectNode) parameters);
            return JSON.writeValueAsString(tool);
        } catch (JacksonException notJson) {
            return toolJson;
        }
    }

    private static void stripSchema(ObjectNode schema) {
        ANNOTATIONS.forEach(schema::remove);
        SCHEMA_MAPS.stream().map(schema::get).filter(n -> n instanceof ObjectNode)
                .forEach(map -> map.values().forEach(JsonToolSchemaCompactor::stripIfSchema));
        SCHEMA_LISTS.stream().map(schema::get).filter(n -> n instanceof ArrayNode)
                .forEach(list -> list.values().forEach(JsonToolSchemaCompactor::stripIfSchema));
        SCHEMA_VALUES.stream().map(schema::get).forEach(JsonToolSchemaCompactor::stripIfSchema);
    }

    private static void stripIfSchema(JsonNode node) {
        if (node instanceof ObjectNode object) {
            stripSchema(object);
        }
    }
}
