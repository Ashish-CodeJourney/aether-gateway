package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TailCommandTest {

    @TempDir
    Path home;

    private static String entry(String id, String key, String model, String createdAt) {
        return """
                {"id":"%s","api_key_id":"%s","route_alias":"%s","provider":"p","model":"%s","streamed":false,
                 "cache_outcome":"MISS","similarity":null,"input_tokens":10,"output_tokens":5,"cost_usd":0.01,"saved_usd":0,
                 "ttfb_ms":20,"total_ms":40,"status":"OK","error_code":null,"created_at":"%s"}
                """.formatted(id, key, model + "-alias", model, createdAt);
    }

    private static String newestFirst(String... entries) {
        return "[" + String.join(",", entries) + "]";
    }

    private static Supplier<StubAdminServer.Reply> sequence(String... bodies) {
        AtomicInteger calls = new AtomicInteger();
        return () -> new StubAdminServer.Reply(200, bodies[Math.min(calls.getAndIncrement(), bodies.length - 1)]);
    }

    private Environment env(StubAdminServer server, int polls, List<Duration> pauses) {
        AtomicInteger remaining = new AtomicInteger(polls - 1);
        return new Environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home, home, false,
                duration -> {
                    pauses.add(duration);
                    return remaining.getAndDecrement() > 0;
                });
    }

    private static List<String> ids(String stdout) {
        return stdout.lines().map(line -> line.split("\t")[1]).toList();
    }

    @Test
    void firstPollPrintsRecentEntriesOldestFirst() {
        String e1 = entry("r-1", "k-1", "gpt", "2026-11-30T10:00:01Z");
        String e2 = entry("r-2", "k-1", "gpt", "2026-11-30T10:00:02Z");
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 200, newestFirst(e2, e1))) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("""
                    2026-11-30T10:00:01Z\tr-1\tOK\tk-1\tgpt-alias\tp\tgpt\tMISS\t10\t5\t0.01\t40
                    2026-11-30T10:00:02Z\tr-2\tOK\tk-1\tgpt-alias\tp\tgpt\tMISS\t10\t5\t0.01\t40
                    """);
        }
    }

    @Test
    void laterPollsPrintOnlyEntriesNotSeenBefore() {
        String e1 = entry("r-1", "k-1", "gpt", "2026-11-30T10:00:01Z");
        String e2 = entry("r-2", "k-1", "gpt", "2026-11-30T10:00:02Z");
        String e3 = entry("r-3", "k-1", "gpt", "2026-11-30T10:00:03Z");
        List<Duration> pauses = Collections.synchronizedList(new ArrayList<>());
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests",
                sequence(newestFirst(e1), newestFirst(e2, e1), newestFirst(e3, e2, e1)))) {
            CliRunner.Result result = CliRunner.run(env(server, 3, pauses), "tail", "--interval", "500ms");

            assertThat(ids(result.stdout())).containsExactly("r-1", "r-2", "r-3");
            assertThat(pauses).first().isEqualTo(Duration.ofMillis(500));
            assertThat(server.requests()).hasSize(3);
        }
    }

    @Test
    void filtersByModelAndByKeyNameResolvedToId() {
        String keys = "[{\"id\":\"k-1\",\"name\":\"ci\"},{\"id\":\"k-2\",\"name\":\"batch\"}]";
        String body = newestFirst(
                entry("r-4", "k-1", "claude", "2026-11-30T10:00:04Z"),
                entry("r-3", "k-2", "gpt", "2026-11-30T10:00:03Z"),
                entry("r-2", "k-1", "gpt", "2026-11-30T10:00:02Z"));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, keys).on("GET", "/admin/requests", 200, body)) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail", "--key", "ci", "--model", "gpt");

            assertThat(ids(result.stdout())).containsExactly("r-2");
        }
    }

    @Test
    void modelFilterAlsoMatchesTheRouteAlias() {
        String body = newestFirst(entry("r-1", "k-1", "gpt", "2026-11-30T10:00:01Z"));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 200, body)) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail", "--model", "gpt-alias");

            assertThat(ids(result.stdout())).containsExactly("r-1");
        }
    }

    @Test
    void linesLimitsTheBacklogOnTheFirstPoll() {
        String body = newestFirst(
                entry("r-3", "k", "m", "2026-11-30T10:00:03Z"),
                entry("r-2", "k", "m", "2026-11-30T10:00:02Z"),
                entry("r-1", "k", "m", "2026-11-30T10:00:01Z"));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 200, body)) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail", "--lines", "2");

            assertThat(ids(result.stdout())).containsExactly("r-2", "r-3");
            assertThat(server.requests().getFirst().query()).isEqualTo("limit=100");
        }
    }

    @Test
    void jsonModeStreamsOneEntryPerLine() {
        String body = newestFirst(entry("r-2", "k", "m", "2026-11-30T10:00:02Z"), entry("r-1", "k", "m", "2026-11-30T10:00:01Z"));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 200, body)) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail", "--json");

            List<String> lines = result.stdout().lines().toList();
            assertThat(lines).hasSize(2);
            assertThat(lines.getFirst()).startsWith("{\"id\":\"r-1\"").endsWith("}");
        }
    }

    @Test
    void aTransientFailureIsReportedAndPollingContinues() {
        AtomicInteger calls = new AtomicInteger();
        String body = newestFirst(entry("r-1", "k", "m", "2026-11-30T10:00:01Z"));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests",
                () -> calls.getAndIncrement() == 0 ? new StubAdminServer.Reply(503, "") : new StubAdminServer.Reply(200, body))) {
            CliRunner.Result result = CliRunner.run(env(server, 2, new ArrayList<>()), "tail");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stderr()).contains("SERVER_ERROR").contains("retrying");
            assertThat(ids(result.stdout())).containsExactly("r-1");
        }
    }

    @Test
    void aRejectedAdminKeyStopsTailing() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 401, "")) {
            CliRunner.Result result = CliRunner.run(env(server, 5, new ArrayList<>()), "tail");

            assertThat(result.exitCode()).isEqualTo(77);
            assertThat(server.requests()).hasSize(1);
        }
    }

    @Test
    void warnsWhenAPollMayHaveMissedEntries() {
        String older = Arrays.stream(new int[]{2, 1}).mapToObj(i -> entry("a-" + i, "k", "m", "2026-11-30T10:00:0" + i + "Z")).collect(Collectors.joining(","));
        String newer = Arrays.stream(new int[]{4, 3}).mapToObj(i -> entry("b-" + i, "k", "m", "2026-11-30T10:00:0" + i + "Z")).collect(Collectors.joining(","));
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", sequence("[" + older + "]", "[" + newer + "]"))) {
            CliRunner.Result result = CliRunner.run(env(server, 2, new ArrayList<>()), "tail", "--limit", "2", "--max-pages", "1");

            assertThat(ids(result.stdout())).containsExactly("a-1", "a-2", "b-3", "b-4");
            assertThat(result.stderr()).contains("may have been missed");
        }
    }

    @Test
    void pagesBackUntilItReachesAnEntryAlreadySeenSoNothingIsSkipped() {
        String a1 = entry("a-1", "k", "m", "2026-11-30T10:00:01Z");
        String a2 = entry("a-2", "k", "m", "2026-11-30T10:00:02Z");
        String c3 = entry("c-3", "k", "m", "2026-11-30T10:00:03Z");
        String c4 = entry("c-4", "k", "m", "2026-11-30T10:00:04Z");
        String c5 = entry("c-5", "k", "m", "2026-11-30T10:00:05Z");
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests",
                sequence(newestFirst(a2, a1), newestFirst(c5, c4), newestFirst(c3, a2)))) {
            CliRunner.Result result = CliRunner.run(env(server, 2, new ArrayList<>()), "tail", "--limit", "2");

            assertThat(ids(result.stdout())).containsExactly("a-1", "a-2", "c-3", "c-4", "c-5");
            assertThat(result.stderr()).doesNotContain("may have been missed");
            assertThat(server.requests()).extracting(StubAdminServer.Recorded::query).containsExactly(
                    "limit=2", "limit=2", "limit=2&before=2026-11-30T10:00:04Z&beforeId=c-4");
        }
    }

    @Test
    void aShortOlderPageEndsPagingWithoutAWarning() {
        String a1 = entry("a-1", "k", "m", "2026-11-30T10:00:01Z");
        String a2 = entry("a-2", "k", "m", "2026-11-30T10:00:02Z");
        String c4 = entry("c-4", "k", "m", "2026-11-30T10:00:04Z");
        String c5 = entry("c-5", "k", "m", "2026-11-30T10:00:05Z");
        String c3 = entry("c-3", "k", "m", "2026-11-30T10:00:03Z");
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests",
                sequence(newestFirst(a2, a1), newestFirst(c5, c4), newestFirst(c3)))) {
            CliRunner.Result result = CliRunner.run(env(server, 2, new ArrayList<>()), "tail", "--limit", "2");

            assertThat(ids(result.stdout())).containsExactly("a-1", "a-2", "c-3", "c-4", "c-5");
            assertThat(result.stderr()).doesNotContain("may have been missed");
            assertThat(server.requests()).hasSize(3);
        }
    }

    @Test
    void stopsPagingAtMaxPagesAndWarns() {
        AtomicInteger calls = new AtomicInteger();
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", () -> {
            int n = calls.getAndIncrement();
            return new StubAdminServer.Reply(200, newestFirst(
                    entry("e-" + (2 * n + 1), "k", "m", "2026-11-30T10:00:%02dZ".formatted(50 - 2 * n)),
                    entry("e-" + (2 * n + 2), "k", "m", "2026-11-30T10:00:%02dZ".formatted(49 - 2 * n))));
        })) {
            CliRunner.Result result = CliRunner.run(env(server, 2, new ArrayList<>()), "tail", "--limit", "2", "--max-pages", "3");

            assertThat(server.requests()).hasSize(4);
            assertThat(result.stderr()).contains("may have been missed");
            assertThat(ids(result.stdout())).hasSize(8);
        }
    }

    @Test
    void theFirstPollDoesNotPageBack() {
        String a1 = entry("a-1", "k", "m", "2026-11-30T10:00:01Z");
        String a2 = entry("a-2", "k", "m", "2026-11-30T10:00:02Z");
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/requests", 200, newestFirst(a2, a1))) {
            CliRunner.Result result = CliRunner.run(env(server, 1, new ArrayList<>()), "tail", "--limit", "2");

            assertThat(server.requests()).hasSize(1);
            assertThat(ids(result.stdout())).containsExactly("a-1", "a-2");
        }
    }
}
