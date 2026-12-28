package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Keeps the guide complete and reachable. */
class TestKitSpringDocumentationTest {

    private static final Path REPO_ROOT = Path.of("..", "..");

    private static String read(String file) throws IOException {
        return Files.readString(REPO_ROOT.resolve(file));
    }

    @Test
    void theGuideShowsTheImportOfEveryAnnotationAndEveryAttribute() throws IOException {
        String guide = read("docs/guides/testkit-spring.md");

        assertThat(guide).contains(
                "import " + AetherSpringTest.class.getName() + ";",
                "import " + SpringAiCassettes.class.getName() + ";",
                "import " + AetherCassette.class.getName() + ";");
        assertThat(Stream.of(AetherCassette.class.getDeclaredMethods()).map(Method::getName))
                .allSatisfy(attribute -> assertThat(guide).contains("| `" + attribute + "` |"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"docs/guides/testkit.md", "docs/guides/spring-ai.md", "docs/spring-boot-starter.md", "docs/guides/feature-status.md"})
    void theGuideIsLinkedFromTheGuidesAReaderComesFrom(String page) throws IOException {
        assertThat(read(page)).contains("testkit-spring.md");
    }

    @Test
    void theGuideIsInTheSidebarOfTheDocsSite() throws IOException {
        assertThat(read("docs-site/astro.config.mjs")).contains("link: '/docs/guides/testkit-spring/'");
    }
}
