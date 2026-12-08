package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.sigv4.AwsCredentials;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class AwsStaticSources {

    private AwsStaticSources() {
    }

    static AwsCredentialSource environment(Map<String, String> env) {
        return () -> credentials(env.get("AWS_ACCESS_KEY_ID"), env.get("AWS_SECRET_ACCESS_KEY"), env.get("AWS_SESSION_TOKEN"))
                .map(Expiring::never);
    }

    static AwsCredentialSource profile(Map<String, String> env, Path home) {
        return () -> {
            String profile = nonBlank(env.get("AWS_PROFILE")).orElse("default");
            Path credentialsFile = nonBlank(env.get("AWS_SHARED_CREDENTIALS_FILE")).map(Path::of).orElse(home.resolve(".aws/credentials"));
            Path configFile = nonBlank(env.get("AWS_CONFIG_FILE")).map(Path::of).orElse(home.resolve(".aws/config"));
            String configSection = "default".equals(profile) ? "default" : "profile " + profile;
            return fromSection(credentialsFile, profile)
                    .or(() -> fromSection(configFile, configSection))
                    .map(Expiring::never);
        };
    }

    private static Optional<AwsCredentials> fromSection(Path file, String section) {
        Map<String, String> values = section(file, section);
        return credentials(values.get("aws_access_key_id"), values.get("aws_secret_access_key"), values.get("aws_session_token"));
    }

    static Map<String, String> section(Path file, String wanted) {
        if (!Files.isReadable(file)) {
            return Map.of();
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read AWS shared file " + file, e);
        }
        Map<String, String> values = new HashMap<>();
        String current = null;
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                current = line.substring(1, line.length() - 1).strip();
                continue;
            }
            int equals = line.indexOf('=');
            if (wanted.equals(current) && equals > 0) {
                values.put(line.substring(0, equals).strip().toLowerCase(), line.substring(equals + 1).strip());
            }
        }
        return Map.copyOf(values);
    }

    static Optional<AwsCredentials> credentials(String accessKeyId, String secretAccessKey, String sessionToken) {
        if (nonBlank(accessKeyId).isEmpty() || nonBlank(secretAccessKey).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AwsCredentials(accessKeyId, secretAccessKey, nonBlank(sessionToken).orElse(null)));
    }

    static Optional<String> nonBlank(String value) {
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.strip());
    }
}
