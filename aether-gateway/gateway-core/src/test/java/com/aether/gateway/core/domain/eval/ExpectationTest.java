package com.aether.gateway.core.domain.eval;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExpectationTest {

    @Test
    void exactMatchPassesOnlyOnTheIdenticalOutput() {
        Expectation exact = Expectation.of("exact", "Bonjour");

        assertThat(exact.mismatch("Bonjour")).isEmpty();
        assertThat(exact.mismatch("Bonjour!")).contains("expected exactly \"Bonjour\"");
    }

    @Test
    void containsPassesWhenTheOutputIncludesTheText() {
        Expectation contains = Expectation.of("contains", "refund");

        assertThat(contains.mismatch("Your refund is on its way")).isEmpty();
        assertThat(contains.mismatch("Your order shipped")).contains("expected the output to contain \"refund\"");
    }

    @Test
    void regexPassesWhenThePatternIsFoundAnywhereInTheOutput() {
        Expectation regex = Expectation.of("regex", "order #\\d+");

        assertThat(regex.mismatch("Thanks, order #1234 is confirmed")).isEmpty();
        assertThat(regex.mismatch("Thanks, order is confirmed")).contains("expected the output to match /order #\\d+/");
    }

    @Test
    void aMissingOutputNeverPasses() {
        assertThat(Expectation.of("contains", "x").mismatch(null)).isPresent();
    }

    @Test
    void anInvalidRegexIsRejectedUpFront() {
        assertThatThrownBy(() -> Expectation.of("regex", "("))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid regex");
    }

    @Test
    void anUnknownTypeIsRejected() {
        assertThatThrownBy(() -> Expectation.of("fuzzy", "be polite"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact, contains, regex, json_schema, judge");
    }

    @Test
    void aMissingValueIsRejected() {
        assertThatThrownBy(() -> Expectation.of("contains", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsItsTypeAndValueForStorage() {
        Expectation regex = Expectation.of("regex", "a+");

        assertThat(regex.type()).isEqualTo("regex");
        assertThat(regex.value()).isEqualTo("a+");
    }

    private static final String ORDER_SCHEMA = """
            {"type":"object","required":["id","status"],
             "properties":{"id":{"type":"integer"},"status":{"type":"string","enum":["open","closed"]},
                           "tags":{"type":"array","items":{"type":"string"}}},
             "additionalProperties":false}
            """;

    @Test
    void jsonSchemaPassesWhenTheOutputIsJsonThatFitsTheSchema() {
        Expectation schema = Expectation.of("json_schema", ORDER_SCHEMA);

        assertThat(schema.type()).isEqualTo("json_schema");
        assertThat(schema.mismatch("{\"id\": 7, \"status\": \"open\", \"tags\": [\"a\", \"b\"]}")).isEmpty();
    }

    @Test
    void jsonSchemaAcceptsJsonWrappedInAMarkdownFence() {
        Expectation schema = Expectation.of("json_schema", ORDER_SCHEMA);

        assertThat(schema.mismatch("```json\n{\"id\": 7, \"status\": \"closed\"}\n```")).isEmpty();
    }

    @Test
    void jsonSchemaReportsWhereTheOutputBreaksTheSchema() {
        Expectation schema = Expectation.of("json_schema", ORDER_SCHEMA);

        assertThat(schema.mismatch("{\"status\": \"open\"}")).contains("$: missing required property \"id\"");
        assertThat(schema.mismatch("{\"id\": \"7\", \"status\": \"open\"}")).contains("$.id: expected integer");
        assertThat(schema.mismatch("{\"id\": 7, \"status\": \"lost\"}")).contains("$.status: not one of the allowed values");
        assertThat(schema.mismatch("{\"id\": 7, \"status\": \"open\", \"tags\": [1]}")).contains("$.tags[0]: expected string");
        assertThat(schema.mismatch("{\"id\": 7, \"status\": \"open\", \"extra\": true}")).contains("$: unexpected property \"extra\"");
    }

    @Test
    void jsonSchemaFailsOutputThatIsNotJson() {
        Expectation schema = Expectation.of("json_schema", ORDER_SCHEMA);

        assertThat(schema.mismatch("Sure! Here is the order.")).hasValueSatisfying(m -> assertThat(m).startsWith("output is not JSON"));
        assertThat(schema.mismatch(null)).isPresent();
    }

    @Test
    void jsonSchemaChecksNumbersBooleansNullAndNestedObjects() {
        Expectation schema = Expectation.of("json_schema", """
                {"type":"object","properties":{"score":{"type":"number"},"ok":{"type":"boolean"},
                 "note":{"type":["string","null"]},"inner":{"type":"object","required":["x"]}}}
                """);

        assertThat(schema.mismatch("{\"score\": 0.5, \"ok\": true, \"note\": null, \"inner\": {\"x\": -1e3}}")).isEmpty();
        assertThat(schema.mismatch("{\"score\": \"high\"}")).contains("$.score: expected number");
        assertThat(schema.mismatch("{\"ok\": 1}")).contains("$.ok: expected boolean");
        assertThat(schema.mismatch("{\"inner\": {}}")).contains("$.inner: missing required property \"x\"");
    }

    @Test
    void anInvalidJsonSchemaIsRejectedUpFront() {
        assertThatThrownBy(() -> Expectation.of("json_schema", "{not json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid JSON schema");
        assertThatThrownBy(() -> Expectation.of("json_schema", "[1]"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid JSON schema");
    }

    @Test
    void aJudgeExpectationCarriesItsRubricAndNeedsAJudgeModelToPass() {
        Expectation judge = Expectation.of("judge", "The reply is polite and mentions the refund");

        assertThat(judge.type()).isEqualTo("judge");
        assertThat(judge.value()).isEqualTo("The reply is polite and mentions the refund");
        assertThat(judge.mismatch("anything")).hasValueSatisfying(m -> assertThat(m).startsWith("no judge model configured"));
    }

    @Test
    void aJudgeExpectationNeedsARubric() {
        assertThatThrownBy(() -> Expectation.of("judge", " ")).isInstanceOf(IllegalArgumentException.class);
    }
}
