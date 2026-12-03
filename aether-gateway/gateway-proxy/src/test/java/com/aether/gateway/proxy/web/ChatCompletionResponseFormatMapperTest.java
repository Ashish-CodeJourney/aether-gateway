package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ResponseFormat;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatCompletionResponseFormatMapperTest {

    private static final JsonMapper SNAKE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private final ChatCompletionDtoMapper mapper = new ChatCompletionDtoMapper();

    private ChatCompletionRequest parse(String responseFormat) {
        return mapper.toDomain(SNAKE.readValue("""
                {"model":"m","messages":[{"role":"user","content":"hi"}],"response_format":%s}
                """.formatted(responseFormat), ChatCompletionRequestDto.class));
    }

    @Test
    void mapsAJsonSchemaFormatWithItsNameSchemaAndStrictness() {
        var format = parse("""
                {"type":"json_schema","json_schema":{"name":"weather","strict":true,
                 "schema":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}}}
                """).responseFormat();

        assertThat(format).isInstanceOfSatisfying(ResponseFormat.JsonSchema.class, schema -> {
            assertThat(schema.name()).isEqualTo("weather");
            assertThat(schema.strict()).isTrue();
            assertThat(schema.schemaJson()).contains("\"city\"");
        });
    }

    @Test
    void mapsJsonObjectAndText() {
        assertThat(parse("{\"type\":\"json_object\"}").responseFormat()).isInstanceOf(ResponseFormat.JsonObject.class);
        assertThat(parse("{\"type\":\"text\"}").responseFormat()).isEqualTo(ResponseFormat.TEXT);
    }

    @Test
    void rejectsAnUnknownFormatType() {
        assertThatThrownBy(() -> parse("{\"type\":\"yaml\"}")).isInstanceOf(IllegalArgumentException.class);
    }
}
