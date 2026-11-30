package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionIdTest {

    @Test
    void acceptsLettersDigitsAndSeparators() {
        assertThat(SessionId.parse("agent-run_42.step:7").value()).isEqualTo("agent-run_42.step:7");
    }

    @Test
    void acceptsAUuid() {
        assertThat(SessionId.parse("3f2b8c1e-8d4a-4f7e-9c3b-2a1d0e9f8b7c").value())
                .isEqualTo("3f2b8c1e-8d4a-4f7e-9c3b-2a1d0e9f8b7c");
    }

    @Test
    void acceptsExactlyTheMaximumLength() {
        String longest = "a".repeat(SessionId.MAX_LENGTH);

        assertThat(SessionId.parse(longest).value()).hasSize(128);
    }

    @Test
    void rejectsOneCharacterOverTheMaximumLength() {
        assertThatThrownBy(() -> SessionId.parse("a".repeat(SessionId.MAX_LENGTH + 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("X-Aether-Session-Id");
    }

    @Test
    void rejectsABlankValue() {
        assertThatThrownBy(() -> SessionId.parse("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsWhitespaceAndOtherPunctuation() {
        assertThatThrownBy(() -> SessionId.parse("a b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionId.parse("a/b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionId.parse("a{b}")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAbsentHeaderMeansNoSession() {
        assertThat(SessionId.fromHeader(null)).isEmpty();
    }

    @Test
    void aPresentHeaderIsParsed() {
        assertThat(SessionId.fromHeader("s1")).contains(new SessionId("s1"));
    }
}
