package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PiiVaultTest {

    private static PiiVault vault() {
        return new PiiVault(Map.of("[EMAIL_1]", "a@b.io", "[SECRET_1]", "line1\n\"quoted\""));
    }

    @Test
    void restoresEveryKnownPlaceholder() {
        assertThat(vault().restore("send to [EMAIL_1], cc [EMAIL_1]")).isEqualTo("send to a@b.io, cc a@b.io");
    }

    @Test
    void leavesUnknownPlaceholdersAndPlainBracketsAlone() {
        assertThat(vault().restore("[EMAIL_2] [note] [EMAIL_1x] [email_1]")).isEqualTo("[EMAIL_2] [note] [EMAIL_1x] [email_1]");
    }

    @Test
    void restoresMultiWordCategoryPlaceholders() {
        var vault = new PiiVault(Map.of("[IP_ADDRESS_12]", "10.0.0.1"));

        assertThat(vault.restore("from [IP_ADDRESS_12].")).isEqualTo("from 10.0.0.1.");
    }

    @Test
    void escapesRestoredValuesForAJsonStringContext() {
        assertThat(vault().restoreJson("{\"k\":\"[SECRET_1]\"}")).isEqualTo("{\"k\":\"line1\\n\\\"quoted\\\"\"}");
    }

    @Test
    void doesNotInterpretRegexReplacementSyntaxInOriginals() {
        var vault = new PiiVault(Map.of("[SECRET_1]", "a$1b\\c"));

        assertThat(vault.restore("[SECRET_1]")).isEqualTo("a$1b\\c");
    }

    @Test
    void anEmptyVaultReturnsTextUnchanged() {
        assertThat(PiiVault.EMPTY.isEmpty()).isTrue();
        assertThat(PiiVault.EMPTY.restore("[EMAIL_1]")).isEqualTo("[EMAIL_1]");
        assertThat(vault().isEmpty()).isFalse();
    }

    @Test
    void isImmutable() {
        var source = new HashMap<String, String>();
        source.put("[EMAIL_1]", "a@b.io");
        var vault = new PiiVault(source);
        source.put("[EMAIL_2]", "c@d.io");

        assertThat(vault.originals()).hasSize(1);
        assertThatThrownBy(() -> vault.originals().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void toStringNeverRevealsOriginals() {
        assertThat(vault().toString()).doesNotContain("a@b.io").contains("2");
    }
}
