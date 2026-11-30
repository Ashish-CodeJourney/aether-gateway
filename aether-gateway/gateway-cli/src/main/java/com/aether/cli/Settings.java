package com.aether.cli;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

public record Settings(String url, Optional<String> adminToken) {

    public static final String DEFAULT_URL = "http://localhost:8080";

    public static Settings resolve(Optional<String> urlFlag, Environment environment) {
        Properties file = readConfigFile(configFile(environment));
        String url = urlFlag.filter(value -> !value.isBlank())
                .or(() -> environment.variable("AETHER_URL"))
                .or(() -> fileValue(file, "url"))
                .orElse(DEFAULT_URL);
        Optional<String> token = environment.variable("AETHER_ADMIN_TOKEN")
                .or(() -> environment.variable("AETHER_ADMIN_API_KEY"))
                .or(() -> fileValue(file, "admin_token"));
        return new Settings(url.replaceAll("/+$", ""), token);
    }

    public String requireAdminToken() {
        return adminToken.orElseThrow(() -> new CliException("CONFIG_MISSING",
                "No admin key configured",
                "Set AETHER_ADMIN_TOKEN, or add admin_token=<key> to ~/.config/aether/config",
                CliException.CONFIG_ERROR));
    }

    static Path configFile(Environment environment) {
        Path base = environment.variable("XDG_CONFIG_HOME").map(Path::of).orElse(environment.home().resolve(".config"));
        return base.resolve("aether").resolve("config");
    }

    private static Optional<String> fileValue(Properties properties, String key) {
        return Optional.ofNullable(properties.getProperty(key)).map(String::trim).filter(value -> !value.isEmpty());
    }

    private static Properties readConfigFile(Path file) {
        Properties properties = new Properties();
        if (!Files.isRegularFile(file)) {
            return properties;
        }
        try {
            properties.load(new StringReader(Files.readString(file)));
            return properties;
        } catch (IOException e) {
            throw new CliException("CONFIG_UNREADABLE", "Cannot read " + file + ": " + e.getMessage(),
                    "Check the file's permissions", CliException.CONFIG_ERROR);
        }
    }
}
