package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CodexSetupCommandTest {

    private static final String PROVIDER = """
            [model_providers.aether]
            name = "Aether Gateway"
            base_url = "http://gw/v1"
            env_key = "AETHER_API_KEY"
            wire_api = "responses"
            """;

    @TempDir
    Path home;

    private Environment env(Map<String, String> variables) {
        return new Environment(variables, home, home.resolve("repo"), false, d -> false);
    }

    private Path config() {
        return home.resolve(".codex/config.toml");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private CliRunner.Result setup(String... extra) {
        String[] args = Stream.concat(
                Stream.of("setup", "codex", "--gateway-url", "http://gw/"), Arrays.stream(extra)).toArray(String[]::new);
        return CliRunner.run(env(Map.of()), args);
    }

    @Test
    void createsTheCodexConfigWithAGatewayProviderThatReadsTheKeyFromTheEnvironment() throws IOException {
        CliRunner.Result result = setup();

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(config())).isEqualTo("model_provider = \"aether\"\n\n" + PROVIDER);
        assertThat(result.stdout()).isEqualTo(config() + "\n");
        assertThat(result.stderr()).contains("http://gw/v1/responses").contains("AETHER_API_KEY");
    }

    @Test
    void mergesIntoAnExistingConfigReplacingOnlyTheProviderSettings() throws IOException {
        write(config(), """
                model = "o3"
                model_provider = "openai"

                [model_providers.aether]
                base_url = "http://old/v1"

                [mcp_servers.docs]
                command = "docs-server"
                """);

        CliRunner.Result result = setup();

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(config())).isEqualTo("""
                model = "o3"
                model_provider = "aether"

                [mcp_servers.docs]
                command = "docs-server"

                """ + PROVIDER);
    }

    @Test
    void addsTheProviderSelectionAboveTheFirstTable() throws IOException {
        write(config(), """
                model = "o3"

                [mcp_servers.docs]
                command = "docs-server"
                """);

        setup();

        assertThat(Files.readString(config())).isEqualTo("""
                model = "o3"
                model_provider = "aether"

                [mcp_servers.docs]
                command = "docs-server"

                """ + PROVIDER);
    }

    @Test
    void dryRunPrintsTheDiffAndWritesNothing() throws IOException {
        write(config(), "model = \"o3\"\n");

        CliRunner.Result result = setup("--dry-run");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(config())).isEqualTo("model = \"o3\"\n");
        assertThat(result.stdout()).isEqualTo("""
                --- %1$s
                +++ %1$s
                 model = "o3"
                +model_provider = "aether"
                +
                +[model_providers.aether]
                +name = "Aether Gateway"
                +base_url = "http://gw/v1"
                +env_key = "AETHER_API_KEY"
                +wire_api = "responses"
                """.formatted(config()));
    }

    @Test
    void reRunningChangesNothing() {
        setup();

        CliRunner.Result again = setup("--json");

        assertThat(again.stdout()).contains("\"changed\":false").contains("\"written\":false");
        assertThat(again.stderr()).contains("already");
    }

    @Test
    void honoursCodexHome() throws IOException {
        Path codexHome = home.resolve("elsewhere");

        CliRunner.run(env(Map.of("CODEX_HOME", codexHome.toString())), "setup", "codex", "--gateway-url", "http://gw");

        assertThat(Files.readString(codexHome.resolve("config.toml"))).contains("base_url = \"http://gw/v1\"");
        assertThat(Files.exists(config())).isFalse();
    }

    @Test
    void refusesAConfigWithAMalformedTableHeader() throws IOException {
        write(config(), "[model_providers.x\nname = \"x\"\n");

        CliRunner.Result result = setup();

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("SETTINGS_INVALID");
        assertThat(Files.readString(config())).isEqualTo("[model_providers.x\nname = \"x\"\n");
    }

    @Test
    void refusesAConfigWithMultiLineStringsItCannotSafelyEdit() throws IOException {
        write(config(), "instructions = \"\"\"\n[not a table]\n\"\"\"\n");

        CliRunner.Result result = setup();

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("SETTINGS_INVALID");
    }

    @Test
    void envClientsAcceptDryRunAndPrintTheSameExports() {
        CliRunner.Result result = CliRunner.run(env(Map.of()), "setup", "aider", "--key", "k", "--gateway-url", "http://gw", "--shell", "bash", "--dry-run");

        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).startsWith("export OPENAI_API_BASE='http://gw/v1'");
    }
}
