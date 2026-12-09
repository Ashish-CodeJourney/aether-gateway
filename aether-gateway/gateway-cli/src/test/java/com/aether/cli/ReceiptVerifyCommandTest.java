package com.aether.cli;

import com.aether.gateway.core.domain.receipt.Receipt;
import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReceiptVerifyCommandTest {

    private static final ReceiptKeyRing RING = ReceiptKeyRing.generate("k1");

    @TempDir
    Path home;

    private Environment env(String url) {
        return new Environment(Map.of("AETHER_URL", url), home, home, false, d -> false);
    }

    private static String keysBody(ReceiptKeyRing ring) {
        return "{\"keys\":[" + String.join(",", ring.publicKeys().entrySet().stream()
                .map(e -> "{\"key_id\":\"" + e.getKey() + "\",\"algorithm\":\"Ed25519\",\"public_key\":\"" + e.getValue() + "\",\"active\":true}")
                .toList()) + "]}";
    }

    private static Receipt receipt(String servedModel) {
        return new Receipt("rcpt_1", new BigDecimal("0.002"), new BigDecimal("0.02"), 0, new BigDecimal("0.018"),
                "smart", servedModel, "smart", "cheap", null, "miss", false, List.of("tier", "whitespace"));
    }

    private static String signed() {
        return RING.sign(receipt("small-model")).toJson();
    }

    private static String header(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static StubAdminServer gateway() {
        return StubAdminServer.start().on("GET", "/.well-known/aether-receipt-keys", 200, keysBody(RING));
    }

    @Test
    void aGenuineReceiptVerifiesWithExitZero() {
        try (StubAdminServer server = gateway()) {
            CliRunner.Result result = CliRunner.run(env(server.url()), "receipt", "verify", header(signed()));

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).contains("valid").contains("k1").contains("rcpt_1");
        }
    }

    @Test
    void noAdminKeyIsNeededBecauseThePublicKeysArePublic() {
        try (StubAdminServer server = gateway()) {
            CliRunner.run(env(server.url()), "receipt", "verify", header(signed()));

            assertThat(server.requests().getFirst().adminKey()).isNull();
        }
    }

    @Test
    void aReceiptWhoseFieldsWereAlteredFailsWithExitOne() {
        String tampered = signed().replace("small-model", "frontier-model");
        try (StubAdminServer server = gateway()) {
            CliRunner.Result result = CliRunner.run(env(server.url()), "receipt", "verify", header(tampered));

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stderr()).contains("INVALID_SIGNATURE");
        }
    }

    @Test
    void aReceiptSignedByAKeyTheGatewayDoesNotPublishFailsWithExitOne() {
        String foreign = ReceiptKeyRing.generate("k9").sign(receipt("small-model")).toJson();
        try (StubAdminServer server = gateway()) {
            CliRunner.Result result = CliRunner.run(env(server.url()), "--json", "receipt", "verify", header(foreign));

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stderr()).contains("UNKNOWN_SIGNING_KEY");
        }
    }

    @Test
    void theRawReceiptJsonIsAcceptedAsWellAsTheHeaderValue() {
        try (StubAdminServer server = gateway()) {
            CliRunner.Result result = CliRunner.run(env(server.url()), "--json", "receipt", "verify", signed());

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).contains("\"valid\":true");
        }
    }

    @Test
    void inputThatIsNotAReceiptIsAUsageError() {
        try (StubAdminServer server = gateway()) {
            CliRunner.Result result = CliRunner.run(env(server.url()), "receipt", "verify", "not-a-receipt");

            assertThat(result.exitCode()).isEqualTo(2);
            assertThat(result.stderr()).contains("MALFORMED_RECEIPT");
        }
    }

    @Test
    void anUnreachableGatewayIsATemporaryFailure() {
        String url;
        try (StubAdminServer server = gateway()) {
            url = server.url();
        }

        CliRunner.Result result = CliRunner.run(env(url), "receipt", "verify", header(signed()));

        assertThat(result.exitCode()).isEqualTo(75);
    }
}
