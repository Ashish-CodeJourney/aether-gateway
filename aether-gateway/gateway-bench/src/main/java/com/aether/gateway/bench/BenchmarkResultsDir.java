package com.aether.gateway.bench;

import java.nio.file.Path;

/**
 * Resolves where experiment runners write CSV/SVG/Markdown artefacts.
 * Temporary stub that still mirrors the old tracked-path default so the
 * unit test can fail first; the next commit redirects the default under
 * {@code build/}.
 */
public final class BenchmarkResultsDir {

    public static final String PROPERTY = "aether.bench.resultsDir";
    public static final String ENV = "AETHER_BENCH_RESULTS_DIR";

    private BenchmarkResultsDir() {
    }

    public static Path resolve() {
        return resolve(System.getenv(ENV), System.getProperty(PROPERTY));
    }

    static Path resolve(String envValue, String propertyValue) {
        if (envValue != null && !envValue.isBlank()) {
            return Path.of(envValue).toAbsolutePath().normalize();
        }
        if (propertyValue != null && !propertyValue.isBlank()) {
            return Path.of(propertyValue).toAbsolutePath().normalize();
        }
        // Deliberately wrong: matches the pre-fix hard-coded tracked path.
        return Path.of("../../benchmark/results").toAbsolutePath().normalize();
    }
}
