package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialsCommandTest {

    private static final String SUMMARY = """
            {"name":"team-a-openai","key_id":"primary","created_at":"2026-12-09T10:00:00Z","updated_at":"2026-12-09T10:00:00Z"}
            """;

    @TempDir
    Path home;

    private Environment env(StubAdminServer server) {
        return CliRunner.environment(Map.of("AETHER_URL", server.url(), "AETHER_ADMIN_TOKEN", "admin-secret"), home);
    }

    private Path secretFile(String secret) throws Exception {
        return Files.writeString(home.resolve("secret.txt"), secret + "\n");
    }

    @Test
    void listShowsCredentialNamesAndKeyIdsOnly() {
        try (StubAdminServer server = StubAdminServer.start().on("GET", "/admin/provider-credentials", 200, "[" + SUMMARY + "]")) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "list", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(result.stdout()).isEqualTo("team-a-openai\tprimary\t2026-12-09T10:00:00Z\n");
        }
    }

    @Test
    void createReadsTheSecretFromAFileAndNeverPrintsIt() throws Exception {
        try (StubAdminServer server = StubAdminServer.start().on("POST", "/admin/provider-credentials", 201, SUMMARY)) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "create", "team-a-openai",
                    "--secret-file", secretFile("sk-from-file-123").toString());

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"name\":\"team-a-openai\",\"secret\":\"sk-from-file-123\"}");
            assertThat(result.stdout() + result.stderr()).doesNotContain("sk-from-file-123");
        }
    }

    @Test
    void rotateReadsTheSecretFromStdinWhenTheFileIsADash() {
        InputStream original = System.in;
        System.setIn(new ByteArrayInputStream("sk-from-stdin-456\n".getBytes(StandardCharsets.UTF_8)));
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/provider-credentials/team-a-openai", 200, SUMMARY)) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "rotate", "team-a-openai", "--secret-file", "-");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).isEqualTo("{\"secret\":\"sk-from-stdin-456\"}");
            assertThat(result.stdout() + result.stderr()).doesNotContain("sk-from-stdin-456");
        } finally {
            System.setIn(original);
        }
    }

    @Test
    void thereIsNoWayToPassTheSecretOnTheCommandLine() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "create", "team-a-openai", "--secret", "sk-argv");

            assertThat(result.exitCode()).isNotZero();
            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    void anEmptySecretFileIsRefusedBeforeCallingTheGateway() throws Exception {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "create", "team-a-openai",
                    "--secret-file", secretFile("  ").toString());

            assertThat(result.exitCode()).isNotZero();
            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    void deleteRemovesTheCredential() {
        try (StubAdminServer server = StubAdminServer.start().on("DELETE", "/admin/provider-credentials/team-a-openai", 204, "")) {
            CliRunner.Result result = CliRunner.run(env(server), "credentials", "delete", "team-a-openai");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests()).singleElement().extracting(StubAdminServer.Recorded::method).isEqualTo("DELETE");
        }
    }

    @Test
    void keysProviderCredentialsSetsAKeysBroughtCredentials() {
        String stored = "{\"providers\":{\"openai-main\":\"team-a-openai\"}}";
        try (StubAdminServer server = StubAdminServer.start().on("PUT", "/admin/api-keys/k-1/provider-credentials", 200, stored)) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "provider-credentials", "k-1",
                    "--set", "openai-main=team-a-openai", "--plain");

            assertThat(result.exitCode()).isZero();
            assertThat(server.requests().getFirst().body()).isEqualTo(stored);
            assertThat(result.stdout()).isEqualTo("openai-main\tteam-a-openai\n");
        }
    }

    @Test
    void keysProviderCredentialsShowsAndClearsTheMapping() {
        String stored = "{\"providers\":{\"openai-main\":\"team-a-openai\"}}";
        try (StubAdminServer server = StubAdminServer.start()
                .on("GET", "/admin/api-keys/k-1/provider-credentials", 200, stored)
                .on("PUT", "/admin/api-keys/k-1/provider-credentials", 200, "{\"providers\":{}}")) {
            assertThat(CliRunner.run(env(server), "keys", "provider-credentials", "k-1", "--plain").stdout())
                    .isEqualTo("openai-main\tteam-a-openai\n");

            CliRunner.Result cleared = CliRunner.run(env(server), "keys", "provider-credentials", "k-1", "--clear");
            assertThat(cleared.exitCode()).isZero();
            assertThat(server.requests().getLast().body()).isEqualTo("{\"providers\":{}}");
        }
    }

    @Test
    void aMalformedSetIsRefusedBeforeCallingTheGateway() {
        try (StubAdminServer server = StubAdminServer.start()) {
            CliRunner.Result result = CliRunner.run(env(server), "keys", "provider-credentials", "k-1", "--set", "openai-main");

            assertThat(result.exitCode()).isNotZero();
            assertThat(server.requests()).isEmpty();
        }
    }
}
