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
}
