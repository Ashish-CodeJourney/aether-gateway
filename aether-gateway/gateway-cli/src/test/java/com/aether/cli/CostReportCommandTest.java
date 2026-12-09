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
            [{"group_value":"gpt-4o","request_count":3,"input_tokens":100,"output_tokens":50,"cost_usd":0.25,"saved_usd":0.0},
             {"group_value":"claude-sonnet","request_count":10,"input_tokens":1000,"output_tokens":500,"cost_usd":1.5,"saved_usd":0.125}]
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
                    .contains("\"group_by\":\"model\"")
                    .contains("\"totals\":{\"request_count\":13,\"input_tokens\":1100,\"output_tokens\":550,\"cost_usd\":1.75,\"saved_usd\":0.125}");
        }
    }

    @Test
    void keyFilterResolvesANameToItsIdAndAsksTheGatewayForThatKeyOnly() {
        String keys = "[{\"id\":\"k-1\",\"name\":\"ci\"},{\"id\":\"k-2\",\"name\":\"batch\"}]";
        String usage = """
                [{"group_value":"k-1","request_count":1,"input_tokens":1,"output_tokens":1,"cost_usd":0.5,"saved_usd":0}]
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
        String usage = "[{\"group_value\":\"gpt\",\"request_count\":3,\"input_tokens\":30,\"output_tokens\":9,\"cost_usd\":0.4,\"saved_usd\":0}]";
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

    @Test
    void costCanBeGroupedByEndCustomerOrFeature() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/usage", 200, "[]")) {
            assertThat(CliRunner.run(env(server, false), "cost", "report", "--group-by", "customer").exitCode()).isZero();
            assertThat(query(server)).containsEntry("groupBy", "customer");

            assertThat(CliRunner.run(env(server, false), "cost", "report", "--group-by", "feature").exitCode()).isZero();
            assertThat(query(server)).containsEntry("groupBy", "feature");
        }
    }
}
