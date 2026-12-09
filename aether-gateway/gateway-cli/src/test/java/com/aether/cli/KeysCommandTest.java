package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class KeysCommandTest {

    private static final String KEYS = """
            [{"id":"k-1","name":"ci","key_prefix":"aeth_ab","tags":["team-a"],"rps_limit":5,"concurrency_limit":null,
              "monthly_token_budget":null,"monthly_usd_budget":null,"enabled":true,"created_at":"2026-11-01T10:00:00Z"},
             {"id":"k-2","name":"batch","key_prefix":"aeth_cd","tags":[],"rps_limit":null,"concurrency_limit":null,
              "monthly_token_budget":1000,"monthly_usd_budget":null,"enabled":false,"created_at":"2026-11-02T10:00:00Z"}]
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
                {"summary":{"id":"k-9","name":"ci","key_prefix":"aeth_zz","tags":["a","b"],"enabled":true,
                 "created_at":"2026-11-01T10:00:00Z"},"raw_key":"aeth_zz_secret"}
                """;
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys", 201, created)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create", "--name", "ci", "--tag", "a", "--tag", "b", "--rps-limit", "7",
                    "--concurrency-limit", "3", "--monthly-token-budget", "1000");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("aeth_zz_secret\n");
            assertThat(result.stderr()).contains("k-9").contains("will not be shown again");
            assertThat(server.requests().getFirst().body())
                    .contains("\"name\":\"ci\"").contains("\"tags\":[\"a\",\"b\"]").contains("\"rps_limit\":7")
                    .contains("\"concurrency_limit\":3").contains("\"monthly_token_budget\":1000");
        }
    }

    @Test
    void createSendsTheMaximumReasoningBudget() {
        String created = "{\"summary\":{\"id\":\"k-9\"},\"raw_key\":\"aeth_zz_secret\"}";
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys", 201, created)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "create", "--name", "ci", "--max-reasoning-budget", "8192");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).contains("\"max_reasoning_budget_tokens\":8192");
        }
    }

    @Test
    void createAsJsonReturnsTheWholeServerResponse() {
        String created = "{\"summary\":{\"id\":\"k-9\"},\"raw_key\":\"aeth_zz_secret\"}";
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

    @Test
    void allowlistWithIpsReplacesTheKeysAllowlist() {
        String stored = "{\"allowed_ips\":[\"10.0.0.0/8\",\"203.0.113.9\"]}";
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/api-keys/k-1/ip-allowlist", 200, stored)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "allowlist", "k-1", "--ip", "10.0.0.0/8", "--ip", "203.0.113.9", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("10.0.0.0/8\n203.0.113.9\n");
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"allowed_ips\":[\"10.0.0.0/8\",\"203.0.113.9\"]}");
        }
    }

    @Test
    void allowlistWithClearRemovesTheRestriction() {
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/api-keys/k-1/ip-allowlist", 200, "{\"allowed_ips\":[]}")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "allowlist", "k-1", "--clear");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"allowed_ips\":[]}");
            assertThat(result.stderr()).contains("any address");
        }
    }

    @Test
    void allowlistWithoutOptionsShowsTheCurrentAllowlist() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys/k-1/ip-allowlist", 200, "{\"allowed_ips\":[\"10.0.0.0/8\"]}")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "allowlist", "k-1", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("10.0.0.0/8\n");
        }
    }

    private static final String WATCHED = "{\"anomaly_action\":\"block\",\"multiplier\":4,\"min_spend_usd\":2.5,\"paused\":true,\"alert_count\":1}";

    @Test
    void anomalyWithActionWatchesTheKey() {
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/api-keys/k-1/spend-anomaly", 200, WATCHED)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "anomaly", "k-1", "--action", "block", "--multiplier", "4",
                    "--min-spend-usd", "2.5", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body())
                    .isEqualTo("{\"anomaly_action\":\"block\",\"multiplier\":4,\"min_spend_usd\":2.5}");
            assertThat(result.stdout()).isEqualTo("block\t4\t2.5\tpaused\t1\n");
        }
    }

    @Test
    void customerBudgetsWithADefaultAndOverridesReplacesTheKeysBudgets() {
        String stored = "{\"default_monthly_usd\":25,\"overrides\":{\"acme\":100}}";
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/api-keys/k-1/customer-budgets", 200, stored)) {
            CliRunner.Result result = CliRunner.run(env(server),
                    "keys", "customer-budgets", "k-1", "--default", "25", "--customer", "acme=100", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("*\t25\nacme\t100\n");
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"default_monthly_usd\":25,\"overrides\":{\"acme\":100}}");
        }
    }

    @Test
    void anomalyWithoutOptionsShowsTheKeysState() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys/k-1/spend-anomaly", 200, WATCHED)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "anomaly", "k-1", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("block\t4\t2.5\tpaused\t1\n");
        }
    }

    @Test
    void customerBudgetsWithClearRemovesEveryBudget() {
        try (StubAdminServer server = StubAdminServer.start()
                .on("PUT", "/admin/api-keys/k-1/customer-budgets", 200, "{\"default_monthly_usd\":null,\"overrides\":{}}")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "customer-budgets", "k-1", "--clear");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"overrides\":{}}");
            assertThat(result.stderr()).contains("no customer budgets");
        }
    }

    @Test
    void anomalyUnpauseLetsAPausedKeyServeAgain() {
        String unpaused = "{\"anomaly_action\":\"block\",\"multiplier\":4,\"min_spend_usd\":2.5,\"paused\":false,\"alert_count\":1}";
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/api-keys/k-1/spend-anomaly/unpause", 200, unpaused)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "anomaly", "k-1", "--unpause");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stderr()).contains("unpaused");
        }
    }

    @Test
    void customerBudgetsWithoutOptionsShowsTheCurrentBudgets() {
        try (StubAdminServer server = StubAdminServer.start()
                .on("GET", "/admin/api-keys/k-1/customer-budgets", 200, "{\"default_monthly_usd\":null,\"overrides\":{\"acme\":5}}")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "customer-budgets", "k-1", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("acme\t5\n");
        }
    }

    @Test
    void anomalyOffStopsWatchingTheKey() {
        try (StubAdminServer server = StubAdminServer.start().on("DELETE", "/admin/api-keys/k-1/spend-anomaly", 204, "")) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "anomaly", "k-1", "--off");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stderr()).contains("no longer watched");
        }
    }

    @Test
    void aMalformedCustomerBudgetIsAUsageError() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "customer-budgets", "k-1", "--customer", "acme");

            assertThat(result.exitCode()).isEqualTo(2);
            assertThat(server.requests()).isEmpty();
        }
    }
}
