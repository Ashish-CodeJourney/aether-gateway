package com.aether.gateway.bench;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

public final class ResultsDirectory {

    static final String ENV_VAR = "AETHER_BENCH_RESULTS_DIR";
    private static final String DEFAULT = "build/bench-results";

    private ResultsDirectory() {
    }

    public static Path fromEnvironment() {
        return from(System.getenv());
    }

    static Path from(Map<String, String> environment) {
        String configured = Optional.ofNullable(environment.get(ENV_VAR))
                .filter(value -> !value.isBlank())
                .orElse(DEFAULT);
        return Path.of(configured).toAbsolutePath().normalize();
    }
}
