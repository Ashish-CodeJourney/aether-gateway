package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class KeysCommandTest {

    private static final String KEYS = """
            [{"id":"k-1","name":"ci","keyPrefix":"aeth_ab","tags":["team-a"],"rpsLimit":5,"concurrencyLimit":null,
              "monthlyTokenBudget":null,"monthlyUsdBudget":null,"enabled":true,"createdAt":"2026-11-01T10:00:00Z"},
             {"id":"k-2","name":"batch","keyPrefix":"aeth_cd","tags":[],"rpsLimit":null,"concurrencyLimit":null,
              "monthlyTokenBudget":1000,"monthlyUsdBudget":null,"enabled":false,"createdAt":"2026-11-02T10:00:00Z"}]
            """;

    @TempDir
    Path home;

    private Environment env(StubAdminServer server) {
        return CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "admin-secret"), home);
    }

    @Test
    void listAsJsonWrapsTheServerKeysInAnOkEnvelopeAndSendsTheAdminKey() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, KEYS)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "list", "--json");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).startsWith("{\"ok\":true,\"data\":[{\"id\":\"k-1\"");
            assertThat(result.stdout()).contains("\"id\":\"k-2\"");
            assertThat(result.stderr()).isEmpty();
            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::adminKey).isEqualTo("admin-secret");
        }
    }

    @Test
    void listAsPlainPrintsOneTabSeparatedRecordPerKeyWithNoHeader() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, KEYS)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "list", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("""
                    k-1\tci\taeth_ab\tenabled\tteam-a
                    k-2\tbatch\taeth_cd\tdisabled\t
                    """);
        }
    }

    @Test
    void listWithoutAFormatFlagOnAPipeDefaultsToPlain() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, KEYS)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "list");

            assertThat(result.stdout()).startsWith("k-1\tci\taeth_ab\tenabled");
        }
    }

    @Test
    void listOnATerminalPrintsAnAlignedTableWithAHeader() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, KEYS)) {
            Environment tty = new Environment(env(server).variables(), home, home, true, d -> false);
            CliRunner.Result result = CliRunner.run(tty, "keys", "list");

            assertThat(result.stdout().lines().toList()).containsExactly(
                    "ID   NAME   PREFIX   STATUS    TAGS",
                    "k-1  ci     aeth_ab  enabled   team-a",
                    "k-2  batch  aeth_cd  disabled");
        }
    }

    @Test
    void createPostsTheNameAndTagsAndPrintsTheRawKeyOnceWithAWarningOnStderr() {
        String created = """
                {"summary":{"id":"k-9","name":"ci","keyPrefix":"aeth_zz","tags":["a","b"],"enabled":true,
                 "createdAt":"2026-11-01T10:00:00Z"},"rawKey":"aeth_zz_secret"}
                """;
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys", 201, created)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create", "--name", "ci", "--tag", "a", "--tag", "b", "--rps-limit", "7");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("aeth_zz_secret\n");
            assertThat(result.stderr()).contains("k-9").contains("will not be shown again");
            assertThat(server.requests().getFirst().body())
                    .contains("\"name\":\"ci\"").contains("\"tags\":[\"a\",\"b\"]").contains("\"rpsLimit\":7");
        }
    }

    @Test
    void createSendsTheMaximumReasoningBudget() {
        String created = "{\"summary\":{\"id\":\"k-9\"},\"rawKey\":\"aeth_zz_secret\"}";
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys", 201, created)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create", "--name", "ci", "--max-reasoning-budget", "8192");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).contains("\"max_reasoning_budget_tokens\":8192");
        }
    }

    @Test
    void createAsJsonReturnsTheWholeServerResponse() {
        String created = "{\"summary\":{\"id\":\"k-9\"},\"rawKey\":\"aeth_zz_secret\"}";
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys", 201, created)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create", "--name", "ci", "--json");

            assertThat(result.stdout()).isEqualTo("{\"ok\":true,\"data\":" + created + "}\n");
        }
    }

    @Test
    void createWithoutANameIsAUsageError() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create");

            assertThat(result.exitCode()).isEqualTo(2);
            assertThat(result.stdout()).isEmpty();
            assertThat(result.stderr()).contains("--name");
            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    void revokeDeletesTheKeyAndConfirmsOnStderr() {
        try (StubAdminServer server = StubAdminServer.start().on("DELETE", "/admin/api-keys/k-1", 204, "")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "revoke", "k-1");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("k-1\n");
            assertThat(result.stderr()).contains("Revoked API key k-1");
            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::method).isEqualTo("DELETE");
        }
    }

    @Test
    void revokingAnUnknownKeyFailsWithNotFound() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "revoke", "nope", "--json");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stdout()).contains("\"ok\":false").contains("\"code\":\"NOT_FOUND\"");
            assertThat(result.stderr()).contains("NOT_FOUND");
        }
    }
}
