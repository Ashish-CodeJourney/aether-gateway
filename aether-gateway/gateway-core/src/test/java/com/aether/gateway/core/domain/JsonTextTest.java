package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Text that is not complete JSON is told from text that is, without a JSON library. */
class JsonTextTest {

    @ParameterizedTest
    @ValueSource(strings = {"{}", " { } ", "[]", "null", "true", "false", "0", "-1.5e+10", "\"\"", "\"a \\\"b\\\" \\u00e9 \\\\ \\/\"",
            "{\"id\":42,\"a\":[1,{\"b\":null}],\"c\":\"}\"}", "\n[1 , 2]\t"})
    void completeJsonIsRead(String json) {
        assertThat(JsonText.isJson(json)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "{", "{\"id\":4", "{\"id\"", "{\"id\":}", "{\"id\":42}{\"page\":1}", "{\"a\":1,}", "[1,]", "[1", "{a:1}", "{'a':1}",
            "tru", "nul", "01", "1.", "-", "1e", ".5", "+1", "\"open", "\"bad \\x\"", "\"bad \\u12g4\"", "\"line\nbreak\"", "{} x", "NaN", "{1:2}"})
    void anythingElseIsNot(String text) {
        assertThat(JsonText.isJson(text)).isFalse();
    }

    @Test
    void nestingWithoutEndIsNotFollowedUntilTheStackIsFull() {
        assertThat(JsonText.isJson("[".repeat(100_000) + "]".repeat(100_000))).isFalse();
        assertThat(JsonText.isJson("[".repeat(400) + "]".repeat(400))).isTrue();
        assertThat(JsonText.isJson(null)).isFalse();
    }

    @Test
    void theValuesAreThere() {
        assertThat(JsonText.parse("{\"function\":{\"name\":\"look\\u0075p\\n\"},\"list\":[true,null,1.5]}")).contains(
                Map.of("function", Map.of("name", "lookup\n"), "list", Arrays.asList(true, null, "1.5")));
        assertThat(JsonText.parse("[]")).contains(List.of());
    }
}
