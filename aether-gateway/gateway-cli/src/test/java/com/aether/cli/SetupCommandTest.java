package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SetupCommandTest {

    @TempDir
    Path home;

    private Environment env(Map<String, String> variables) {
        return new Environment(variables, home, home.resolve("repo"), false, d -> false);
    }

    @Test
    void setupClaudeCodeWritesTheSameSettingsAsTheClaudeCodeSetupAlias() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "claude-code", "--key", "k", "--gateway-url", "http://gw", "--scope", "local");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(home.resolve("repo/.claude/settings.local.json"))).isEqualTo("""
                {
                  "env": {
                    "ANTHROPIC_BASE_URL": "http://gw",
                    "ANTHROPIC_AUTH_TOKEN": "k"
                  }
                }
                """);
        assertThat(result.stderr()).contains("/v1/messages");
    }

    @Test
    void openAiSdkPrintsBashExportsForTheChatCompletionsBaseUrlAndWritesNoFiles() throws IOException {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "openai-sdk", "--key", "k", "--gateway-url", "http://gw/", "--shell", "bash");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo("""
                export OPENAI_BASE_URL='http://gw/v1'
                export OPENAI_API_KEY='k'
                """);
        assertThat(result.stderr()).contains("http://gw/v1/chat/completions");
        try (var files = Files.list(home)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void eachShellGetsItsOwnSyntaxWithQuotesEscaped() {
        assertThat(exports("zsh")).isEqualTo("export OPENAI_BASE_URL='http://gw/v1'\nexport OPENAI_API_KEY='a'\\''b'\n");
        assertThat(exports("fish")).isEqualTo("set -gx OPENAI_BASE_URL 'http://gw/v1'\nset -gx OPENAI_API_KEY 'a\\'b'\n");
        assertThat(exports("powershell")).isEqualTo("$env:OPENAI_BASE_URL = 'http://gw/v1'\n$env:OPENAI_API_KEY = 'a''b'\n");
    }

    @Test
    void fishEscapesBackslashesInsideQuotes() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "openai-sdk", "--key", "a\\b", "--gateway-url", "http://gw", "--shell", "fish");

        assertThat(result.stdout()).endsWith("set -gx OPENAI_API_KEY 'a\\\\b'\n");
    }

    private String exports(String shell) {
        return CliRunner.run(env(Map.of()), "setup", "openai-sdk", "--key", "a'b", "--gateway-url", "http://gw", "--shell", shell).stdout();
    }

    @Test
    void theShellDefaultsToTheUsersLoginShell() {
        CliRunner.Result result = CliRunner.run(env(Map.of("SHELL", "/usr/bin/fish", "AETHER_API_KEY", "k")), "setup", "openai-sdk", "--gateway-url", "http://gw");

        assertThat(result.stdout()).startsWith("set -gx OPENAI_BASE_URL 'http://gw/v1'");
    }

    @Test
    void anUnknownLoginShellFallsBackToBash() {
        CliRunner.Result result = CliRunner.run(env(Map.of("SHELL", "/bin/tcsh", "AETHER_API_KEY", "k")), "setup", "openai-sdk", "--gateway-url", "http://gw");

        assertThat(result.stdout()).startsWith("export OPENAI_BASE_URL=");
    }

    @Test
    void openAiSdkAsJsonListsTheVariables() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "openai-sdk", "--key", "k", "--gateway-url", "http://gw", "--shell", "bash", "--json");

        assertThat(result.stdout()).isEqualTo(
                "{\"ok\":true,\"data\":{\"shell\":\"bash\",\"variables\":{\"OPENAI_BASE_URL\":\"http://gw/v1\",\"OPENAI_API_KEY\":\"k\"}}}\n");
    }

    @Test
    void aiderPrintsItsOwnBaseUrlVariable() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "aider", "--key", "k", "--gateway-url", "http://gw", "--shell", "bash");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo("""
                export OPENAI_API_BASE='http://gw/v1'
                export OPENAI_API_KEY='k'
                """);
        assertThat(result.stderr()).contains("/v1/chat/completions").contains("--model openai/");
    }

    @Test
    void envClientsNeedAKey() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "aider", "--gateway-url", "http://gw");

        assertThat(result.exitCode()).isEqualTo(78);
        assertThat(result.stderr()).contains("CONFIG_MISSING").contains("Aider");
        assertThat(result.stdout()).isEmpty();
    }

    @Test
    void anUnsupportedShellIsAUsageError() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "openai-sdk", "--key", "k", "--shell", "csh");

        assertThat(result.exitCode()).isEqualTo(2);
    }
}
