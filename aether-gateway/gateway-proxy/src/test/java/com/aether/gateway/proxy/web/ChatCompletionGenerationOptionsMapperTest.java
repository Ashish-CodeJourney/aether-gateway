package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatCompletionGenerationOptionsMapperTest {

    private static final JsonMapper SNAKE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private final ChatCompletionDtoMapper mapper = new ChatCompletionDtoMapper();

    private ChatCompletionRequest parse(String extraFields) {
        return mapper.toDomain(SNAKE.readValue("""
                {"model":"m","messages":[{"role":"user","content":"hi"}]%s}
                """.formatted(extraFields), ChatCompletionRequestDto.class));
    }

    @Test
    void mapsEverySamplingFieldAClientSends() {
        var request = parse(",\"max_tokens\":256,\"stop\":[\"END\",\"STOP\"],\"top_p\":0.9,\"top_k\":40,\"seed\":7,\"temperature\":0.2");

        assertThat(request.options()).isEqualTo(new GenerationOptions(256, List.of("END", "STOP"), 0.9, 40, 7L));
        assertThat(request.temperature()).isEqualTo(0.2);
    }

    @Test
    void acceptsASingleStopString() {
        assertThat(parse(",\"stop\":\"END\"").options().stop()).containsExactly("END");
    }

    @Test
    void acceptsMaxCompletionTokensAsOpenAisNewerName() {
        assertThat(parse(",\"max_completion_tokens\":512").options().maxTokens()).isEqualTo(512);
    }

    @Test
    void prefersMaxCompletionTokensWhenBothAreSent() {
        assertThat(parse(",\"max_tokens\":100,\"max_completion_tokens\":512").options().maxTokens()).isEqualTo(512);
    }

    @Test
    void aRequestWithNoSamplingFieldsHasNoOptions() {
        assertThat(parse("").options()).isEqualTo(GenerationOptions.NONE);
    }
}
