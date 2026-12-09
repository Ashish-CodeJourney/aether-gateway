package com.aether.gateway.proxy.web;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class JsonToolSchemaCompactorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonToolSchemaCompactor compactor = new JsonToolSchemaCompactor();

    private static final String TOOL = """
            {"type":"function","function":{"name":"create_ticket","description":"Opens a support ticket","strict":true,
             "parameters":{"type":"object","description":"The ticket","examples":[{"title":"x"}],"required":["title","description"],
              "properties":{
                "title":{"type":"string","description":"Short summary","examples":["Login broken"]},
                "description":{"type":"string","description":"Full text"},
                "tags":{"type":"array","items":{"type":"string","description":"One tag","enum":["a","b"]}},
                "owner":{"anyOf":[{"type":"string","description":"email"},{"type":"null"}]}
              },
              "$defs":{"Owner":{"type":"object","description":"Someone"}}}}}
            """;

    private JsonNode compacted() {
        return JSON.readTree(compactor.compact(TOOL));
    }

    @Test
    void stripsDescriptionsAndExamplesFromEverySchemaNode() {
        assertThat(compactor.compact(TOOL)).doesNotContain("Short summary", "Full text", "One tag", "email", "Someone", "Login broken", "The ticket");
    }

    @Test
    void keepsTheToolNameItsOwnDescriptionAndStrictFlag() {
        JsonNode function = compacted().get("function");

        assertThat(function.get("name").asString()).isEqualTo("create_ticket");
        assertThat(function.get("description").asString()).isEqualTo("Opens a support ticket");
        assertThat(function.get("strict").asBoolean()).isTrue();
    }

    @Test
    void keepsEveryStructuralKeywordSoToolCallsValidateTheSame() {
        JsonNode parameters = compacted().get("function").get("parameters");

        assertThat(parameters.get("required").toString()).isEqualTo("[\"title\",\"description\"]");
        assertThat(parameters.get("properties").get("tags").get("items").get("enum").toString()).isEqualTo("[\"a\",\"b\"]");
        assertThat(parameters.get("properties").get("owner").get("anyOf").size()).isEqualTo(2);
    }

    @Test
    void aPropertyNamedDescriptionIsAParameterNotAnAnnotationAndIsKept() {
        JsonNode properties = compacted().get("function").get("parameters").get("properties");

        assertThat(properties.has("description")).isTrue();
        assertThat(properties.get("description").get("type").asString()).isEqualTo("string");
    }

    @Test
    void aToolThatIsNotJsonIsReturnedUnchanged() {
        assertThat(compactor.compact("not json")).isEqualTo("not json");
    }
}
