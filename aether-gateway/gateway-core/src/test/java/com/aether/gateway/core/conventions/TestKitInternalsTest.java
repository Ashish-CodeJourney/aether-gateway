package com.aether.gateway.core.conventions;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What the TestKit's two modules share is public only because Java has no other way, and is nobody else's to use. */
class TestKitInternalsTest {

    private static final Path REPOSITORY = Path.of("..", "..");
    private static final String INTERNALS = "com.aether.gateway.testkit.internal";
    private static final List<String> THEIRS = List.of("aether-testkit", "aether-testkit-spring");

    private static boolean belongsToTheTestKit(Path file) {
        return THEIRS.stream().anyMatch(module -> file.startsWith(REPOSITORY.resolve("aether-gateway").resolve(module)));
    }

    private static boolean namesThem(Path file) {
        try {
            return Files.readString(file).contains(INTERNALS);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void nothingOutsideTheTestKitUsesItsInternals() throws IOException {
        try (Stream<Path> files = Stream.concat(Files.walk(REPOSITORY.resolve("aether-gateway")), Files.walk(REPOSITORY.resolve("examples")))) {
            List<Path> users = files.filter(file -> file.toString().endsWith(".java")).filter(TestKitInternalsTest::namesThem).toList();

            assertThat(users).anyMatch(TestKitInternalsTest::belongsToTheTestKit);
            assertThat(users).filteredOn(file -> !belongsToTheTestKit(file) && !file.endsWith("TestKitInternalsTest.java")).isEmpty();
        }
    }

    @Test
    void thePublishedJavadocLeavesThemOut() throws IOException {
        assertThat(Files.readString(Path.of("..", "build.gradle.kts"))).contains("exclude(\"" + INTERNALS.replace('.', '/') + "/**\")");
    }
}
