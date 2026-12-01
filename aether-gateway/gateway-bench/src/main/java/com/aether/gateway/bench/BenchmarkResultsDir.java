package com.aether.gateway.bench;

import java.nio.file.Path;

/**
 * Resolves where experiment runners write CSV/SVG/Markdown artefacts.
 * Defaults under {@code build/} so a normal Gradle build cannot dirty
 * tracked {@code benchmark/results/}; {@code make bench} overrides via
 * {@link #ENV} / {@link #PROPERTY}.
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
        return Path.of("build", "benchmark-results").toAbsolutePath().normalize();
    }
}
