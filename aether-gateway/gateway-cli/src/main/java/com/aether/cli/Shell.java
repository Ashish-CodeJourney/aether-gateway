package com.aether.cli;

import java.nio.file.Path;
import java.util.Arrays;

enum Shell {
    bash, zsh, fish, powershell;

    String export(String name, String value) {
        return switch (this) {
            case bash, zsh -> "export " + name + "='" + value.replace("'", "'\\''") + "'";
            case fish -> "set -gx " + name + " '" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
            case powershell -> "$env:" + name + " = '" + value.replace("'", "''") + "'";
        };
    }

    static Shell of(Environment environment) {
        String login = environment.variable("SHELL").map(path -> Path.of(path).getFileName().toString()).orElse("");
        return Arrays.stream(values()).filter(shell -> shell.name().equals(login)).findFirst().orElse(bash);
    }
}
