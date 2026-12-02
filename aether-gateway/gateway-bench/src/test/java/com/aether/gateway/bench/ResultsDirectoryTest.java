package com.aether.gateway.bench;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ResultsDirectoryTest {

    @Test
    void writesUnderTheBuildDirectoryByDefaultSoANormalBuildLeavesTrackedFilesAlone() {
        Path dir = ResultsDirectory.from(Map.of());

        assertThat(dir).isEqualTo(Path.of("build/bench-results").toAbsolutePath().normalize());
    }

    @Test
    void writesWhereAetherBenchResultsDirPointsWhenSet() {
        Path dir = ResultsDirectory.from(Map.of("AETHER_BENCH_RESULTS_DIR", "../../benchmark/results"));

        assertThat(dir).isEqualTo(Path.of("../../benchmark/results").toAbsolutePath().normalize());
    }

    @Test
    void ignoresABlankSetting() {
        Path dir = ResultsDirectory.from(Map.of("AETHER_BENCH_RESULTS_DIR", "  "));

        assertThat(dir).isEqualTo(Path.of("build/bench-results").toAbsolutePath().normalize());
    }
}
