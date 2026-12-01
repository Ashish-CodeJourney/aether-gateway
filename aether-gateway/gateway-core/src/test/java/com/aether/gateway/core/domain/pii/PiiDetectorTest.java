package com.aether.gateway.core.domain.pii;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PiiDetectorTest {

    private static final Set<PiiCategory> ALL = EnumSet.allOf(PiiCategory.class);

    private static List<String> found(String text, PiiCategory category) {
        return PiiDetector.detect(text, ALL).stream()
                .filter(match -> match.category() == category)
                .map(PiiMatch::value)
                .toList();
    }

    @Test
    void reportsTheExactSpanOfEachMatch() {
        String text = "mail jane.doe@example.com now";

        List<PiiMatch> matches = PiiDetector.detect(text, ALL);

        assertThat(matches).containsExactly(new PiiMatch(PiiCategory.EMAIL, 5, 25, "jane.doe@example.com"));
    }

    @Test
    void returnsMatchesInTextOrder() {
        List<PiiMatch> matches = PiiDetector.detect("ip 10.0.0.1 then a@b.io", ALL);

        assertThat(matches).extracting(PiiMatch::category).containsExactly(PiiCategory.IP_ADDRESS, PiiCategory.EMAIL);
    }

    @Test
    void findsNothingInPlainText() {
        assertThat(PiiDetector.detect("Summarise the quarterly report in three bullets.", ALL)).isEmpty();
    }

    @Test
    void onlyRunsTheRequestedCategories() {
        String text = "a@b.io and 10.0.0.1";

        assertThat(PiiDetector.detect(text, EnumSet.of(PiiCategory.IP_ADDRESS)))
                .extracting(PiiMatch::category).containsExactly(PiiCategory.IP_ADDRESS);
        assertThat(PiiDetector.detect(text, Set.of())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jane.doe@example.com", "j+tag@mail.co.uk", "first_last@sub.domain.org", "x%y@example.io"})
    void detectsEmails(String email) {
        assertThat(found("contact " + email + ".", PiiCategory.EMAIL)).containsExactly(email);
    }

    @ParameterizedTest
    @ValueSource(strings = {"user@localhost", "@example.com", "name@", "a@b.c"})
    void ignoresThingsThatAreNotEmails(String text) {
        assertThat(found(text, PiiCategory.EMAIL)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"+1 415-555-0132", "(415) 555-0132", "415-555-0132", "+44 20 7946 0958", "415.555.0132", "+14155550132"})
    void detectsPhoneNumbers(String phone) {
        assertThat(found("call " + phone + " today", PiiCategory.PHONE)).containsExactly(phone);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-11-30", "version 1.2.3", "order 12345", "1-2-3", "4155550132", "at 12:30:45", "12-345-6789"})
    void ignoresNumbersThatAreNotPhoneNumbers(String text) {
        assertThat(found(text, PiiCategory.PHONE)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111111", "4111 1111 1111 1111", "4111-1111-1111-1111", "340000000000009", "5500 0000 0000 0004"})
    void detectsCreditCardNumbersThatPassLuhn(String card) {
        assertThat(found("card " + card + " exp", PiiCategory.CREDIT_CARD)).containsExactly(card);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111112", "1234 5678 1234 5678", "123456789012", "100000000008", "41111111111111111111"})
    void ignoresDigitStringsThatAreNotCards(String text) {
        assertThat(found("ref " + text, PiiCategory.CREDIT_CARD)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GB82WEST12345698765432", "GB82 WEST 1234 5698 7654 32", "DE89370400440532013000", "FR1420041010050500013M02606"})
    void detectsIbansWithValidChecksums(String iban) {
        assertThat(found("pay to " + iban + " please", PiiCategory.IBAN)).containsExactly(iban);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GB82WEST12345698765433", "XX00 ABCD 1234 5678", "AB12CD", "GB50WEST1234"})
    void ignoresIbanShapedStringsWithBadChecksums(String text) {
        assertThat(found("pay to " + text, PiiCategory.IBAN)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"123-45-6789", "078-05-1120"})
    void detectsSocialSecurityNumbers(String ssn) {
        assertThat(found("ssn " + ssn + ".", PiiCategory.SSN)).containsExactly(ssn);
    }

    @ParameterizedTest
    @ValueSource(strings = {"000-12-3456", "666-12-3456", "912-12-3456", "123-00-4567", "123-45-0000", "1123-45-6789", "123-45-67890", "123456789"})
    void ignoresInvalidSocialSecurityNumbers(String text) {
        assertThat(found("id " + text, PiiCategory.SSN)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "192.168.1.254", "255.255.255.255", "8.8.8.8", "0.0.0.0"})
    void detectsIpv4Addresses(String ip) {
        assertThat(found("host " + ip + ".", PiiCategory.IP_ADDRESS)).containsExactly(ip);
    }

    @ParameterizedTest
    @ValueSource(strings = {"version 1.2.3", "v1.2.3.4", "256.1.1.1", "1.2.3.4.5", "1.2.3", "10.0.0.01", "pi is 3.14159"})
    void ignoresVersionNumbersAndOutOfRangeDottedQuads(String text) {
        assertThat(found(text, PiiCategory.IP_ADDRESS)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2001:db8:85a3::8a2e:370:7334", "2001:0db8:85a3:0000:0000:8a2e:0370:7334", "fe80::1", "::1"})
    void detectsIpv6Addresses(String ip) {
        assertThat(found("host " + ip + " up", PiiCategory.IP_ADDRESS)).containsExactly(ip);
    }

    @ParameterizedTest
    @ValueSource(strings = {"12:30:45", "1:2:3:4:5:6:7:8:9", "2001:db8::85a3::1", "a:b", "12345::1", "std::vector"})
    void ignoresColonSeparatedTextThatIsNotIpv6(String text) {
        assertThat(found("at " + text + " ok", PiiCategory.IP_ADDRESS)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "AKIAIOSFODNN7EXAMPLE",
            "ASIAJEXAMPLEXEG2JICE",
            "ghp_abcdefghijklmnopqrstuvwxyzABCDEFGHIJ",
            "github_pat_11ABCDEFG0123456789_abcdefghijklmnopqrstuvwxyz",
            "sk-proj-abcdefghijklmnopqrstuvwxyz012345",
            "sk-abcdefghijklmnopqrstuvwxyz0123456789",
            "sk-ant-api03-abcdefghijklmnopqrstuvwxyz-0123",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
    })
    void detectsCommonSecrets(String secret) {
        assertThat(found("key=" + secret + " end", PiiCategory.SECRET)).containsExactly(secret);
    }

    @Test
    void detectsAPrivateKeyBlockAsOneSecret() {
        String block = "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA7\nabc==\n-----END RSA PRIVATE KEY-----";

        assertThat(found("here:\n" + block + "\nthanks", PiiCategory.SECRET)).containsExactly(block);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AKIA1234", "sk-short", "ghp_tooShort", "skeleton-key-abcdefghijklmnopqrstuvwxyz", "task-abcdefghijklmnopqrstuvwxyz0123", "eyJhbGciOi", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc"})
    void ignoresTokensThatMerelyResembleSecrets(String text) {
        assertThat(found("value " + text + " end", PiiCategory.SECRET)).isEmpty();
    }

    @Test
    void prefersTheMoreSpecificCategoryWhenMatchesOverlap() {
        List<PiiMatch> matches = PiiDetector.detect("card 4111 1111 1111 1111 ok", ALL);

        assertThat(matches).extracting(PiiMatch::category).containsExactly(PiiCategory.CREDIT_CARD);
    }

    @Test
    void categoryPrecedenceBeatsALongerLowerPriorityMatch() {
        List<PiiMatch> matches = PiiDetector.detect("sk-abcdefghijklmnopqrstuvwxyz@example.com", ALL);

        assertThat(matches).extracting(PiiMatch::category).containsExactly(PiiCategory.SECRET);
    }

    @Test
    void touchingSpansDoNotOverlap() {
        var first = new PiiMatch(PiiCategory.EMAIL, 0, 5, "a@b.c");
        var second = new PiiMatch(PiiCategory.SSN, 5, 8, "xyz");

        assertThat(first.overlaps(second)).isFalse();
        assertThat(second.overlaps(first)).isFalse();
        assertThat(first.overlaps(new PiiMatch(PiiCategory.SSN, 4, 8, "x"))).isTrue();
    }

    @Test
    void neverReturnsOverlappingMatches() {
        List<PiiMatch> matches = PiiDetector.detect("+1 415-555-0132 123-45-6789 4111111111111111 GB82WEST12345698765432", ALL);

        for (int i = 1; i < matches.size(); i++) {
            assertThat(matches.get(i).start()).isGreaterThanOrEqualTo(matches.get(i - 1).end());
        }
        assertThat(matches).extracting(PiiMatch::category)
                .containsExactly(PiiCategory.PHONE, PiiCategory.SSN, PiiCategory.CREDIT_CARD, PiiCategory.IBAN);
    }
}
