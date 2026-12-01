package com.aether.gateway.bench;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Experiment runners used to hard-code {@code ../../benchmark/results}, so a
 * normal {@code ./gradlew build} rewrote tracked CSVs and reports. Default
 * output must stay under {@code build/}; only an explicit override (what
 * {@code make bench} sets) may target the committed results directory.
 */
class BenchmarkResultsDirTest {

    @Test
    void defaultsToABuildDirectoryRatherThanTrackedBenchmarkResults() {
        Path resolved = BenchmarkResultsDir.resolve(null, null);

        assertThat(resolved.toString()).contains(Path.of("build", "benchmark-results").toString());
        assertThat(resolved.normalize().toString())
                .doesNotContain(Path.of("benchmark", "results").toString());
    }

    @Test
    void prefersEnvironmentOverrideUsedByMakeBench() {
        Path committed = Path.of("/tmp/aether-committed-benchmark-results").toAbsolutePath().normalize();

        Path resolved = BenchmarkResultsDir.resolve(committed.toString(), null);

        assertThat(resolved).isEqualTo(committed);
    }

    @Test
    void prefersSystemPropertyWhenEnvironmentIsUnset() {
        Path committed = Path.of("/tmp/aether-property-benchmark-results").toAbsolutePath().normalize();

        Path resolved = BenchmarkResultsDir.resolve(null, committed.toString());

        assertThat(resolved).isEqualTo(committed);
    }

    @Test
    void environmentOverrideWinsOverSystemProperty() {
        Path fromEnv = Path.of("/tmp/aether-env-benchmark-results").toAbsolutePath().normalize();
        Path fromProperty = Path.of("/tmp/aether-prop-benchmark-results").toAbsolutePath().normalize();

        Path resolved = BenchmarkResultsDir.resolve(fromEnv.toString(), fromProperty.toString());

        assertThat(resolved).isEqualTo(fromEnv);
    }
}
