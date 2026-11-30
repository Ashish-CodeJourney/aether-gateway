package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.EnumSet;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PiiPolicyTest {

    @ParameterizedTest
    @CsvSource({"off,OFF", "REDACT,REDACT", "Mask,MASK", "block,BLOCK"})
    void parsesModesCaseInsensitively(String raw, PiiMode expected) {
        assertThat(PiiMode.parse(raw)).isEqualTo(expected);
    }

    @Test
    void rejectsAnUnknownModeNamingTheAllowedValues() {
        assertThatThrownBy(() -> PiiMode.parse("scrub"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("off, redact, mask, block");
    }

    @Test
    void parsesCategoriesCaseInsensitively() {
        assertThat(PiiCategory.parse("ip_address")).isEqualTo(PiiCategory.IP_ADDRESS);
        assertThatThrownBy(() -> PiiCategory.parse("passport")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ofEnablesEveryCategory() {
        assertThat(PiiPolicy.of(PiiMode.MASK)).isEqualTo(new PiiPolicy(PiiMode.MASK, EnumSet.allOf(PiiCategory.class)));
    }

    @Test
    void offIsInactive() {
        assertThat(PiiPolicy.OFF.mode()).isEqualTo(PiiMode.OFF);
        assertThat(PiiPolicy.OFF.active()).isFalse();
        assertThat(PiiPolicy.of(PiiMode.REDACT).active()).isTrue();
        assertThat(new PiiPolicy(PiiMode.BLOCK, EnumSet.noneOf(PiiCategory.class)).active()).isFalse();
    }

    @Test
    void copiesItsCategories() {
        var categories = new HashSet<PiiCategory>();
        categories.add(PiiCategory.EMAIL);
        var policy = new PiiPolicy(PiiMode.REDACT, categories);
        categories.add(PiiCategory.SSN);

        assertThat(policy.categories()).containsExactly(PiiCategory.EMAIL);
    }
}
