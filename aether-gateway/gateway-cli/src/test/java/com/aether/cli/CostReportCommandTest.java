package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class CostReportCommandTest {

    private static final String USAGE = """
            [{"groupValue":"gpt-4o","requestCount":3,"inputTokens":100,"outputTokens":50,"costUsd":0.25,"savedUsd":0.0},
             {"groupValue":"claude-sonnet","requestCount":10,"inputTokens":1000,"outputTokens":500,"costUsd":1.5,"savedUsd":0.125}]
            """;

    @TempDir
    Path home;

    private Environment env(StubAdminServer server, boolean interactive) {
        return new Environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home, home, interactive, d -> false);
    }

    private static Map<String, String> query(StubAdminServer server) {
        return Arrays.stream(server.requests().getLast().query().split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(p -> p[0], p -> URLDecoder.decode(p[1], StandardCharsets.UTF_8)));
    }

    @Test
    void reportsUsageGroupedByModelSortedByCostDescending() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, USAGE)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--since", "2026-11-01T00:00:00Z");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("""
                    claude-sonnet\t10\t1000\t500\t1.5\t0.125
                    gpt-4o\t3\t100\t50\t0.25\t0.0
                    """);
            assertThat(query(server)).containsEntry("groupBy", "model").containsEntry("from", "2026-11-01T00:00:00Z");
        }
    }

    @Test
    void relativeSinceIsMeasuredBackFromNow() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, "[]")) {
            CliRunner.run(env(server, false), "cost", "report", "--since", "7d", "--group-by", "provider");

            Map<String, String> query = query(server);
            Duration window = Duration.between(Instant.parse(query.get("from")), Instant.parse(query.get("to")));
            assertThat(window).isEqualTo(Duration.ofDays(7));
            assertThat(query).containsEntry("groupBy", "provider");
            assertThat(Duration.between(Instant.parse(query.get("to")), Instant.now()).abs()).isLessThan(Duration.ofMinutes(1));
        }
    }

    @Test
    void defaultsToTheLastThirtyDays() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, "[]")) {
            CliRunner.run(env(server, false), "cost", "report");

            Map<String, String> query = query(server);
            assertThat(Duration.between(Instant.parse(query.get("from")), Instant.parse(query.get("to")))).isEqualTo(Duration.ofDays(30));
        }
    }

    @Test
    void humanOutputEndsWithATotalRow() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, USAGE)) {
            CliRunner.Result result = CliRunner.run(env(server, true), "cost", "report", "--since", "1h");

            assertThat(result.stdout().lines().toList()).first().asString().startsWith("MODEL");
            assertThat(result.stdout().lines().toList().getLast()).startsWith("TOTAL").contains("13").contains("1.75").contains("0.125");
        }
    }

    @Test
    void jsonCarriesTheWindowRowsAndTotals() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, USAGE)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--since", "2026-11-01T00:00:00Z", "--json");

            assertThat(result.stdout())
                    .contains("\"from\":\"2026-11-01T00:00:00Z\"")
                    .contains("\"groupBy\":\"model\"")
                    .contains("\"totals\":{\"requestCount\":13,\"inputTokens\":1100,\"outputTokens\":550,\"costUsd\":1.75,\"savedUsd\":0.125}");
        }
    }

    @Test
    void keyFilterResolvesANameToItsIdAndKeepsOnlyThatKeysRow() {
        String keys = "[{\"id\":\"k-1\",\"name\":\"ci\"},{\"id\":\"k-2\",\"name\":\"batch\"}]";
        String usage = """
                [{"groupValue":"k-1","requestCount":1,"inputTokens":1,"outputTokens":1,"costUsd":0.5,"savedUsd":0},
                 {"groupValue":"k-2","requestCount":2,"inputTokens":2,"outputTokens":2,"costUsd":0.7,"savedUsd":0}]
                """;
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, keys).on("GET", "/admin/usage", 200, usage)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--key", "ci", "--group-by", "key");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("k-1\t1\t1\t1\t0.5\t0\n");
            assertThat(query(server)).containsEntry("groupBy", "key").containsEntry("apiKeyId", "k-1");
        }
    }

    @Test
    void keyFilterImpliesGroupingByKey() {
        String keys = "[{\"id\":\"k-1\",\"name\":\"ci\"}]";
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, keys).on("GET", "/admin/usage", 200, "[]")) {
            CliRunner.run(env(server, false), "cost", "report", "--key", "k-1");

            assertThat(query(server)).containsEntry("groupBy", "key");
        }
    }

    @Test
    void keyFilterCanBeCombinedWithAnotherGroupingAndIsAppliedByTheGateway() {
        String keys = "[{\"id\":\"k-1\",\"name\":\"ci\"}]";
        String usage = "[{\"groupValue\":\"gpt\",\"requestCount\":3,\"inputTokens\":30,\"outputTokens\":9,\"costUsd\":0.4,\"savedUsd\":0}]";
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, keys).on("GET", "/admin/usage", 200, usage)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--key", "ci", "--group-by", "model");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("gpt\t3\t30\t9\t0.4\t0\n");
            assertThat(query(server)).containsEntry("groupBy", "model").containsEntry("apiKeyId", "k-1");
        }
    }

    @Test
    void unknownKeyIsNotFound() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--key", "ghost");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stderr()).contains("NOT_FOUND").contains("ghost");
        }
    }

    @Test
    void invalidSinceIsAUsageError() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--since", "yesterday");

            assertThat(result.exitCode()).isEqualTo(2);
            assertThat(result.stderr()).contains("yesterday");
            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    void invalidGroupByIsAUsageError() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server, false), "cost", "report", "--group-by", "route");

            assertThat(result.exitCode()).isEqualTo(2);
        }
    }
}
