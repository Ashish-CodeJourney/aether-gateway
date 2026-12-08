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
        assertThatThrownBy(() -> Expectation.of("judge", "be polite"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact, contains, regex");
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
}
