package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseFormatTest {

    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}},\"required\":[\"city\"]}";

    private static ChatCompletionRequest request(ResponseFormat format) {
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, null,
                GenerationOptions.NONE, format);
    }

    @Test
    void aRequestWithoutAFormatAsksForPlainText() {
        assertThat(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false).responseFormat())
                .isEqualTo(ResponseFormat.TEXT);
    }

    @Test
    void routingToAnUpstreamModelKeepsTheFormat() {
        var format = new ResponseFormat.JsonSchema("weather", SCHEMA, true);

        assertThat(request(format).withModel("upstream").responseFormat()).isEqualTo(format);
    }

    @Test
    void requestsThatDifferOnlyInTheirFormatHaveDifferentCacheKeys() {
        assertThat(CacheKey.exactHash(request(new ResponseFormat.JsonObject())))
                .isNotEqualTo(CacheKey.exactHash(request(ResponseFormat.TEXT)));
        assertThat(CacheKey.exactHash(request(new ResponseFormat.JsonSchema("a", SCHEMA, true))))
                .isNotEqualTo(CacheKey.exactHash(request(new ResponseFormat.JsonSchema("a", SCHEMA, false))));
    }

    @Test
    void aPlainTextFormatLeavesTheCacheKeyUnchanged() {
        assertThat(CacheKey.exactHash(request(ResponseFormat.TEXT)))
                .isEqualTo(CacheKey.exactHash(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false)));
    }
}
