package com.aether.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

public record Environment(Map<String, String> variables, Path home, Path workingDirectory, boolean interactive, Sleeper sleeper) {

    @FunctionalInterface
    public interface Sleeper {
        boolean pause(Duration duration);
    }

    public Environment {
        variables = Map.copyOf(variables);
    }

    public Optional<String> variable(String name) {
        return Optional.ofNullable(variables.get(name)).filter(value -> !value.isBlank());
    }

    public static Environment system() {
        return new Environment(System.getenv(), Path.of(System.getProperty("user.home")), Path.of("").toAbsolutePath(),
                System.console() != null && !"dumb".equals(System.getenv("TERM")), Environment::sleep);
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
