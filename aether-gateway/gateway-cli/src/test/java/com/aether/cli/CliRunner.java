package com.aether.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

final class CliRunner {

    record Result(int exitCode, String stdout, String stderr) {
    }

    private CliRunner() {
    }

    static Environment environment(Map<String, String> variables, Path home) {
        return new Environment(variables, home, home.resolve("project"), false, duration -> false);
    }

    static Result run(Environment environment, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = Aether.run(args, environment,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }
}
