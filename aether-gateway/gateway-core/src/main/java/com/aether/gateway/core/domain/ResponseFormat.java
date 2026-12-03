package com.aether.gateway.core.domain;

public sealed interface ResponseFormat permits ResponseFormat.Text, ResponseFormat.JsonObject, ResponseFormat.JsonSchema {

    ResponseFormat TEXT = new Text();

    record Text() implements ResponseFormat {
    }

    record JsonObject() implements ResponseFormat {
    }

    record JsonSchema(String name, String schemaJson, boolean strict) implements ResponseFormat {
        public JsonSchema {
            if (schemaJson == null || schemaJson.isBlank()) {
                throw new IllegalArgumentException("response_format.json_schema.schema must not be empty");
            }
            name = name == null || name.isBlank() ? "response" : name;
        }
    }
}
