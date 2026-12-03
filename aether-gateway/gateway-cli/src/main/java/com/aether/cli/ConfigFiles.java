package com.aether.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

final class ConfigFiles {

    private ConfigFiles() {
    }

    static Optional<String> read(Path file) {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(file));
        } catch (IOException e) {
            throw new CliException("SETTINGS_UNREADABLE", "Cannot read " + file + ": " + e.getMessage(),
                    "Check the file's permissions", CliException.DOMAIN_FAILURE);
        }
    }

    static void write(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new CliException("SETTINGS_UNWRITABLE", "Cannot write " + file + ": " + e.getMessage(),
                    "Check the directory's permissions", CliException.DOMAIN_FAILURE);
        }
    }
}
