package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClaudeCodeSetupCommandTest {

    @TempDir
    Path home;

    private Environment env(Map<String, String> variables) {
        return new Environment(variables, home, home.resolve("repo"), false, d -> false);
    }

    private Path userSettings() {
        return home.resolve(".claude/settings.json");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void createsUserSettingsWithTheGatewayEnvironment() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup",
                "--key", "aeth_secret_123", "--gateway-url", "http://gw.internal:8080/");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(userSettings())).isEqualTo("""
                {
                  "env": {
                    "ANTHROPIC_BASE_URL": "http://gw.internal:8080",
                    "ANTHROPIC_AUTH_TOKEN": "aeth_secret_123"
                  }
                }
                """);
        assertThat(result.stdout()).isEqualTo(userSettings() + "\n");
        assertThat(result.stderr()).contains("http://gw.internal:8080").contains("/v1/messages");
    }

    @Test
    void mergesIntoExistingSettingsWithoutLosingAnything() throws IOException {
        write(userSettings(), """
                {
                  "model": "opus",
                  "env": {"DISABLE_TELEMETRY": "1", "ANTHROPIC_BASE_URL": "http://old"},
                  "permissions": {"allow": ["Bash(ls)"]}
                }
                """);

        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(userSettings())).isEqualTo("""
                {
                  "model": "opus",
                  "env": {
                    "DISABLE_TELEMETRY": "1",
                    "ANTHROPIC_BASE_URL": "http://gw",
                    "ANTHROPIC_AUTH_TOKEN": "k"
                  },
                  "permissions": {
                    "allow": [
                      "Bash(ls)"
                    ]
                  }
                }
                """);
    }

    @Test
    void projectScopeWritesUnderTheWorkingDirectoryAndWarnsAboutCommittingTheKey() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw", "--scope", "project");

        Path project = home.resolve("repo/.claude/settings.json");
        assertThat(Files.readString(project)).contains("\"ANTHROPIC_AUTH_TOKEN\": \"k\"");
        assertThat(Files.exists(userSettings())).isFalse();
        assertThat(result.stderr()).contains("version control");
    }

    @Test
    void localScopeWritesTheUncommittedLocalSettingsFileWithoutTheCommitWarning() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw", "--scope", "local");

        Path local = home.resolve("repo/.claude/settings.local.json");
        assertThat(Files.readString(local)).contains("\"ANTHROPIC_AUTH_TOKEN\": \"k\"");
        assertThat(Files.exists(home.resolve("repo/.claude/settings.json"))).isFalse();
        assertThat(Files.exists(userSettings())).isFalse();
        assertThat(result.stderr()).doesNotContain("version control");
    }

    @Test
    void dryRunPrintsADiffWithTheTokenRedactedAndWritesNothing() throws IOException {
        write(userSettings(), "{\"model\": \"opus\"}\n");

        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "aeth_secret_123", "--gateway-url", "http://gw", "--dry-run");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(userSettings())).isEqualTo("{\"model\": \"opus\"}\n");
        assertThat(result.stdout()).isEqualTo("""
                --- %1$s
                +++ %1$s
                 {
                -  "model": "opus"
                +  "model": "opus",
                +  "env": {
                +    "ANTHROPIC_BASE_URL": "http://gw",
                +    "ANTHROPIC_AUTH_TOKEN": "aeth_s****"
                +  }
                 }
                """.formatted(userSettings()));
        assertThat(result.stdout()).doesNotContain("secret");
    }

    @Test
    void dryRunAsJsonDescribesThePlannedChange() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw", "--dry-run", "--json");

        assertThat(result.stdout())
                .startsWith("{\"ok\":true,\"data\":{")
                .contains("\"path\":\"" + userSettings() + "\"")
                .contains("\"scope\":\"user\"")
                .contains("\"changed\":true")
                .contains("\"written\":false")
                .contains("\"diff\":[");
    }

    @Test
    void reRunningWithTheSameValuesChangesNothing() {
        CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw");

        CliRunner.Result again = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--gateway-url", "http://gw", "--json");

        assertThat(again.stdout()).contains("\"changed\":false").contains("\"written\":false");
        assertThat(again.stderr()).contains("already");
    }

    @Test
    void takesTheKeyFromTheEnvironmentAndTheUrlFromAetherConfig() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of("AETHER_API_KEY", "from-env", "AETHER_URL", "http://configured")), "claude-code", "setup");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(userSettings())).contains("\"ANTHROPIC_AUTH_TOKEN\": \"from-env\"").contains("\"http://configured\"");
    }

    @Test
    void missingKeyIsAConfigurationError() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup");

        assertThat(result.exitCode()).isEqualTo(78);
        assertThat(result.stderr()).contains("CONFIG_MISSING").contains("--key");
        assertThat(Files.exists(userSettings())).isFalse();
    }

    @Test
    void refusesToOverwriteSettingsThatAreNotValidJson() throws IOException {
        write(userSettings(), "{ not json");

        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k");

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("SETTINGS_INVALID");
        assertThat(Files.readString(userSettings())).isEqualTo("{ not json");
    }

    @Test
    void refusesWhenEnvIsNotAnObject() throws IOException {
        write(userSettings(), "{\"env\": [\"x\"]}");

        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k");

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("SETTINGS_INVALID");
    }

    @Test
    void invalidScopeIsAUsageError() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "claude-code", "setup", "--key", "k", "--scope", "global");

        assertThat(result.exitCode()).isEqualTo(2);
    }
}
