package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoutesCommandTest {

    private static final String ROUTES = """
            [{"alias":"claude","chain":[{"provider":"anthropic","model":"claude-sonnet","weight":null},
                                         {"provider":"openai","model":"gpt-4o","weight":null}]},
             {"alias":"cheap","chain":[{"provider":"groq","model":"llama","weight":3}]}]
            """;

    @TempDir
    Path home;

    private Environment env(StubAdminServer server, boolean interactive) {
        return new Environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home, home, interactive, d -> false);
    }

    @Test
    void showPlainPrintsOneLinePerChainMemberInFailoverOrder() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/routes", 200, ROUTES)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "routes", "show");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("""
                    claude\t1\tanthropic\tclaude-sonnet\t
                    claude\t2\topenai\tgpt-4o\t
                    cheap\t1\tgroq\tllama\t3
                    """);
        }
    }

    @Test
    void showOnATerminalHasAHeader() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/routes", 200, ROUTES)) {
            CliRunner.Result result = CliRunner.run(env(server, true), "routes", "show");

            assertThat(result.stdout().lines().findFirst()).hasValue("ALIAS   #  PROVIDER   MODEL          WEIGHT");
        }
    }

    @Test
    void showAsJsonReturnsTheRoutesVerbatim() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/routes", 200, ROUTES)) {
            CliRunner.Result result = CliRunner.run(env(server, false), "routes", "show", "--json");

            assertThat(result.stdout()).startsWith("{\"ok\":true,\"data\":[{\"alias\":\"claude\",\"chain\":[");
        }
    }

    @Test
    void reloadPostsAndConfirms() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/routes/reload", 200, "")) {
            CliRunner.Result result = CliRunner.run(env(server, false), "routes", "reload", "--json");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("{\"ok\":true,\"data\":{\"reloaded\":true}}\n");
            assertThat(result.stderr()).contains("Routing policy reloaded");
            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::method).isEqualTo("POST");
        }
    }
}
