package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PiiRedactorTest {

    private static final Set<PiiCategory> ALL = EnumSet.allOf(PiiCategory.class);

    @Test
    void replacesEachDetectedValueWithANumberedCategoryPlaceholder() {
        Redaction redaction = PiiRedactor.redact(List.of("mail a@b.io or c@d.io from 10.0.0.1"), ALL);

        assertThat(redaction.texts()).containsExactly("mail [EMAIL_1] or [EMAIL_2] from [IP_ADDRESS_1]");
    }

    @Test
    void reusesThePlaceholderForARepeatedValueAcrossTexts() {
        Redaction redaction = PiiRedactor.redact(List.of("I am a@b.io", "again: a@b.io and c@d.io"), ALL);

        assertThat(redaction.texts()).containsExactly("I am [EMAIL_1]", "again: [EMAIL_1] and [EMAIL_2]");
    }

    @Test
    void recordsThePlaceholderToOriginalMappingInTheVault() {
        Redaction redaction = PiiRedactor.redact(List.of("a@b.io and 123-45-6789"), ALL);

        assertThat(redaction.vault().originals()).isEqualTo(Map.of("[EMAIL_1]", "a@b.io", "[SSN_1]", "123-45-6789"));
    }

    @Test
    void countsEveryOccurrencePerCategory() {
        Redaction redaction = PiiRedactor.redact(List.of("a@b.io a@b.io c@d.io 10.0.0.1"), ALL);

        assertThat(redaction.detections()).isEqualTo(Map.of(PiiCategory.EMAIL, 3L, PiiCategory.IP_ADDRESS, 1L));
    }

    @Test
    void leavesTextWithoutPiiUntouched() {
        Redaction redaction = PiiRedactor.redact(List.of("hello", "world"), ALL);

        assertThat(redaction.texts()).containsExactly("hello", "world");
        assertThat(redaction.vault().isEmpty()).isTrue();
        assertThat(redaction.detections()).isEmpty();
        assertThat(redaction.found()).isFalse();
    }

    @Test
    void skipsPlaceholderNumbersTheCallerAlreadyWroteLiterally() {
        Redaction redaction = PiiRedactor.redact(List.of("template [EMAIL_1] [EMAIL_2]", "real: a@b.io"), ALL);

        assertThat(redaction.texts()).containsExactly("template [EMAIL_1] [EMAIL_2]", "real: [EMAIL_3]");
        assertThat(redaction.vault().originals()).isEqualTo(Map.of("[EMAIL_3]", "a@b.io"));
    }

    @Test
    void onlyRedactsEnabledCategories() {
        Redaction redaction = PiiRedactor.redact(List.of("a@b.io 10.0.0.1"), EnumSet.of(PiiCategory.EMAIL));

        assertThat(redaction.texts()).containsExactly("[EMAIL_1] 10.0.0.1");
        assertThat(redaction.found()).isTrue();
    }

    @Test
    void theOriginalValueNeverAppearsInTheRedactedText() {
        String secret = "AKIAIOSFODNN7EXAMPLE";

        Redaction redaction = PiiRedactor.redact(List.of("key " + secret), ALL);

        assertThat(redaction.texts().getFirst()).doesNotContain(secret).isEqualTo("key [SECRET_1]");
    }
}
