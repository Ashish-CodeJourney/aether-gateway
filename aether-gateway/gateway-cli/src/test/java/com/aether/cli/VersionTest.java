package com.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VersionTest {

    @TempDir
    Path home;

    @Test
    void reportsTheVersionTheCliWasBuiltAs() {
        String buildVersion = System.getProperty("aether.buildVersion");

        CliRunner.Result result = CliRunner.run(CliRunner.environment(Map.of(), home), "--version");

        assertThat(buildVersion).isNotBlank();
        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout().strip()).isEqualTo("aether " + buildVersion);
    }
}
