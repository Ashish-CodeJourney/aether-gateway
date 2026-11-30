package com.aether.gateway.proxy.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ToolArgumentsCanonicalizerTest {

    private final ToolArgumentsCanonicalizer canonicalizer = new ToolArgumentsCanonicalizer();

    @Test
    void keyOrderDoesNotMatter() {
        assertThat(canonicalizer.apply("{\"b\":2,\"a\":1}")).isEqualTo(canonicalizer.apply("{\"a\":1,\"b\":2}"));
    }

    @Test
    void nestedKeyOrderDoesNotMatter() {
        assertThat(canonicalizer.apply("{\"o\":{\"y\":[{\"q\":1,\"p\":2}],\"x\":true}}"))
                .isEqualTo("{\"o\":{\"x\":true,\"y\":[{\"p\":2,\"q\":1}]}}");
    }

    @Test
    void insignificantWhitespaceDoesNotMatter() {
        assertThat(canonicalizer.apply("{ \"a\" :  1 }")).isEqualTo("{\"a\":1}");
    }

    @Test
    void arrayOrderStillMatters() {
        assertThat(canonicalizer.apply("[1,2]")).isNotEqualTo(canonicalizer.apply("[2,1]"));
    }

    @Test
    void differentValuesStayDifferent() {
        assertThat(canonicalizer.apply("{\"a\":1}")).isNotEqualTo(canonicalizer.apply("{\"a\":2}"));
    }

    @Test
    void textThatIsNotJsonIsComparedTrimmed() {
        assertThat(canonicalizer.apply("  not json ")).isEqualTo("not json");
    }
}
