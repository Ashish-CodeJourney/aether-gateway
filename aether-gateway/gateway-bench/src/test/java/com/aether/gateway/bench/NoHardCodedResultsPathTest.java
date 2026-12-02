package com.aether.gateway.bench;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class NoHardCodedResultsPathTest {

    private static final Path MODULES = Path.of("..").toAbsolutePath().normalize();

    @Test
    void noTestWritesToTheTrackedBenchmarkResultsDirectoryDirectly() throws IOException {
        List<Path> offenders;
        try (Stream<Path> files = Files.walk(MODULES)) {
            offenders = files
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> path.toString().contains("/src/"))
                    .filter(NoHardCodedResultsPathTest::hardCodesTheResultsDirectory)
                    .toList();
        }

        assertThat(offenders)
                .as("write experiment output through AETHER_BENCH_RESULTS_DIR (see ResultsDirectory), not ../../benchmark/results")
                .isEmpty();
    }

    private static boolean hardCodesTheResultsDirectory(Path file) {
        try {
            return Files.readString(file).contains("Path.of(\"../../benchmark/results\")");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
