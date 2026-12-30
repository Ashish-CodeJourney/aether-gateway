package com.aether.gateway.testkit.spring;

import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A key for every Spring AI model that asks for one, so that a replaying
 * application starts on a machine that has none, and holds none on a
 * machine that has one. Which properties those are is read from the
 * configuration metadata the model starters on the classpath carry, so
 * no provider is named here.
 */
final class StandInApiKeys {

    static final String VALUE = "aether-testkit-replays-without-a-key";

    private static final String METADATA = "META-INF/spring-configuration-metadata.json";
    private static final Pattern API_KEY = Pattern.compile("\"name\"\\s*:\\s*\"(spring\\.ai\\.[^\"]+\\.api-key)\"");

    private StandInApiKeys() {
    }

    /** Meant to come first, before the application's own properties. */
    static MapPropertySource forModelsOn(ClassLoader classpath) {
        Map<String, Object> keys = metadata(classpath)
                .flatMap(text -> API_KEY.matcher(text).results())
                .map((MatchResult property) -> property.group(1))
                .distinct()
                .collect(Collectors.toMap(name -> name, name -> VALUE));
        return new MapPropertySource("aether-testkit-stand-in-api-keys", keys);
    }

    private static Stream<String> metadata(ClassLoader classpath) {
        try {
            return Collections.list(classpath.getResources(METADATA)).stream().map(StandInApiKeys::read);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private static String read(URL resource) {
        try (InputStream content = resource.openStream()) {
            return new String(content.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("Cannot read " + resource, unreadable);
        }
    }
}
