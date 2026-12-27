package com.aether.gateway.core.conventions;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The modules that go to Maven Central ship a sources jar and a Javadoc
 * jar, so their Javadoc is read by people who have only the library. It
 * says how to use a type, not which requirement, issue or plan phase the
 * type came from.
 *
 * <p>Line and block comments are not looked at: an id there is for the
 * maintainer.
 */
class PublishedJavadocTest {

    private static final Path BUILD_FILE = Path.of("..", "build.gradle.kts");
    private static final Pattern PUBLISHED_MODULES = Pattern.compile("(?s)val publishedModules = mapOf\\((.*?)\\n\\)");
    private static final Pattern MODULE_NAME = Pattern.compile("(?m)^\\s*\"([\\w-]+)\" to ");

    private static List<String> publishedModules() {
        try {
            return PUBLISHED_MODULES.matcher(Files.readString(BUILD_FILE)).results()
                    .flatMap(block -> MODULE_NAME.matcher(block.group(1)).results())
                    .map(name -> name.group(1))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> idsInJavadocOf(String module) {
        return ProductionSources.javaFilesIn(module).stream()
                .flatMap(file -> ProductionSources.javadocOf(file).stream())
                .filter(comment -> !InternalIds.in(comment.text()).isEmpty())
                .map(comment -> comment.file() + ":" + comment.line() + " names " + InternalIds.in(comment.text()))
                .toList();
    }

    @Test
    void noJavadocOfAPublishedModuleNamesAnInternalId() {
        assertThat(publishedModules().stream().flatMap(module -> idsInJavadocOf(module).stream()))
                .as("Javadoc comments of published modules that name an internal id; describe the type or method instead")
                .isEmpty();
    }

    @Test
    void thePublishedModulesAreTheOnesTheBuildSendsToMavenCentral() {
        assertThat(publishedModules())
                .contains("aether-spring-boot-starter", "aether-testkit", "gateway-core", "gateway-router", "gateway-providers")
                .doesNotContain("gateway-proxy", "gateway-cli")
                .allSatisfy(module -> assertThat(ProductionSources.javaFilesIn(module)).as(module).isNotEmpty());
    }

    @Test
    void aJavadocCommentIsReadWholeAndOrdinaryCommentsAreNot() {
        String source = """
                // F1.1: for the maintainer
                /* ADR-001: for the maintainer */
                /**
                 * Answers a chat request.
                 * Issue #109: with attribution.
                 */
                interface Sample {
                }
                """;

        assertThat(ProductionSources.javadoc(Path.of("Sample.java"), source))
                .singleElement()
                .satisfies(comment -> {
                    assertThat(comment.line()).isEqualTo(3);
                    assertThat(InternalIds.in(comment.text())).containsExactly("Issue #109");
                });
    }
}
