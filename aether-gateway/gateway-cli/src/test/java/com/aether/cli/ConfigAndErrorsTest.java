package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigAndErrorsTest {

    @TempDir
    Path home;

    private void writeConfig(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void readsUrlAndTokenFromTheUserConfigFile() throws IOException {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            writeConfig(home.resolve(".config/aether/config"), "url=" + server.url() + "\nadmin_token=from-file\n");

            CliRunner.Result result = CliRunner.run(CliRunner.environment(Map.of(), home), "keys", "list");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().adminKey()).isEqualTo("from-file");
        }
    }

    @Test
    void honoursXdgConfigHome() throws IOException {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            Path xdg = home.resolve("xdg");
            writeConfig(xdg.resolve("aether/config"), "url=" + server.url() + "\nadmin_token=xdg\n");

            CliRunner.run(CliRunner.environment(Map.of("XDG_CONFIG_HOME", xdg.toString()), home), "keys", "list");

            assertThat(server.requests().getFirst().adminKey()).isEqualTo("xdg");
        }
    }

    @Test
    void environmentBeatsConfigFile() throws IOException {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            writeConfig(home.resolve(".config/aether/config"), "url=http://127.0.0.1:1\nadmin_token=from-file\n");
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "from-env"), home);

            CliRunner.run(env, "keys", "list");

            assertThat(server.requests()).extracting(StubAdminServer.Recorded::adminKey).containsExactly("from-env");
        }
    }

    @Test
    void fallsBackToTheServersOwnAdminKeyVariable() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_API_KEY", "server-var"), home);

            CliRunner.run(env, "keys", "list");

            assertThat(server.requests().getFirst().adminKey()).isEqualTo("server-var");
        }
    }

    @Test
    void urlFlagOverridesEverythingElse() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 200, "[]")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", "http://127.0.0.1:1", "AETHER_ADMIN_TOKEN", "t"), home);

            CliRunner.Result result = CliRunner.run(env, "--url", server.url() + "/", "keys", "list");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().path()).isEqualTo("/admin/api-keys");
        }
    }

    @Test
    void missingAdminTokenIsAConfigurationError() {
        CliRunner.Result result = CliRunner.run(CliRunner.environment(Map.of("AETHER_URL", "http://127.0.0.1:1"), home), "keys", "list");

        assertThat(result.exitCode()).isEqualTo(78);
        assertThat(result.stdout()).isEmpty();
        assertThat(result.stderr()).contains("CONFIG_MISSING").contains("AETHER_ADMIN_TOKEN");
    }

    @Test
    void rejectedAdminKeyExitsWithPermissionDenied() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 401, "")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "wrong"), home);

            CliRunner.Result result = CliRunner.run(env, "keys", "list", "--json");

            assertThat(result.exitCode()).isEqualTo(77);
            assertThat(result.stdout()).contains("\"code\":\"UNAUTHORIZED\"").contains("\"transient\":false");
        }
    }

    @Test
    void unreachableGatewayIsATemporaryFailure() {
        Environment env = CliRunner.environment(Map.of("AETHER_URL", "http://127.0.0.1:1", "AETHER_ADMIN_TOKEN", "t"), home);

        CliRunner.Result result = CliRunner.run(env, "keys", "list");

        assertThat(result.exitCode()).isEqualTo(75);
        assertThat(result.stdout()).isEmpty();
        assertThat(result.stderr()).contains("UNREACHABLE").contains("http://127.0.0.1:1");
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503})
    void serverErrorIsATemporaryFailure(int status) {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", status, "down")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home);

            CliRunner.Result result = CliRunner.run(env, "keys", "list", "--json");

            assertThat(result.exitCode()).isEqualTo(75);
            assertThat(result.stdout()).contains("\"code\":\"SERVER_ERROR\"").contains("\"transient\":true");
        }
    }

    @Test
    void anUnexpectedClientErrorJustBelow500IsNotTreatedAsTemporary() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/api-keys", 499, "odd")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home);

            CliRunner.Result result = CliRunner.run(env, "keys", "list", "--json");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stdout()).contains("\"code\":\"HTTP_ERROR\"").contains("\"transient\":false");
        }
    }

    @Test
    void badRequestSurfacesTheServerMessage() {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/routes/reload", 400, "private address rejected")) {
            Environment env = CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "t"), home);

            CliRunner.Result result = CliRunner.run(env, "routes", "reload");

            assertThat(result.exitCode()).isEqualTo(1);
            assertThat(result.stderr()).contains("BAD_REQUEST").contains("private address rejected");
        }
    }

    @Test
    void unknownCommandIsAUsageError() {
        CliRunner.Result result = CliRunner.run(CliRunner.environment(Map.of(), home), "frobnicate");

        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.stdout()).isEmpty();
    }

    @Test
    void helpGoesToStdoutAndDocumentsExitCodes() {
        CliRunner.Result result = CliRunner.run(CliRunner.environment(Map.of(), home), "--help");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).contains("keys").contains("claude-code").contains("75");
    }
}
