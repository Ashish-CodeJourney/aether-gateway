package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.Redaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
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

    @Test
    void theGuideSaysWhatTheSliceDoesNotCheckAndWhatACassetteCannotTell() throws IOException {
        assertThat(read("docs/guides/testkit-spring.md")).contains(":::caution",
                "a routing file can pass its tests and be refused in production",
                "at least " + Redaction.SHORTEST_SECRET + " characters",
                "`GITHUB_ACTIONS`");
    }

    private static List<String> code(String source, boolean imports) {
        return source.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("package "))
                .filter(line -> line.startsWith("import ") == imports).toList();
    }

    private static List<String> sourcesOfTheGuide() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
            return files.filter(file -> file.toString().endsWith("Test.java") && file.getParent().endsWith("guide")).map(file -> {
                try {
                    return Files.readString(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        }
    }

    @Test
    void everyJavaBlockIsCodeThatRunsWithTheImportsItNeeds() throws IOException {
        List<String> sources = sourcesOfTheGuide();
        List<String> blocks = Pattern.compile("(?ms)^```java\\n(.*?)^```$").matcher(read("docs/guides/testkit-spring.md")).results()
                .map(block -> block.group(1)).toList();

        assertThat(blocks).isNotEmpty().allSatisfy(block -> {
            String source = sources.stream().filter(candidate -> Collections.indexOfSubList(code(candidate, false), code(block, false)) >= 0)
                    .findFirst().orElseThrow(() -> new AssertionError("in no test of a guide package:\n" + block));
            String body = String.join("\n", code(block, false));
            assertThat(code(block, true)).containsExactlyElementsOf(code(source, true).stream()
                    .filter(line -> Pattern.compile("(?<![\\w.])" + line.replaceAll(".*\\.|;", "") + "\\b").matcher(body).find()).toList());
        });
    }

    @Test
    void theRoutingFileOfTheQuickstartIsOneATestRunsOn() throws IOException {
        assertThat(read("docs/guides/testkit-quickstart.md")).contains(
                "```yaml\n" + Files.readString(Path.of("src/test/resources/routing-quickstart.yaml")) + "```");
    }

    @ParameterizedTest
    @ValueSource(strings = {"docs/guides/testkit.md", "docs/guides/spring-ai.md", "docs/spring-boot-starter.md", "docs/guides/feature-status.md"})
    void theGuideIsLinkedFromTheGuidesAReaderComesFrom(String page) throws IOException {
        assertThat(read(page)).contains("testkit-spring.md");
    }

    @Test
    void theGuideIsInTheSidebarOfTheDocsSite() throws IOException {
        assertThat(read("docs-site/astro.config.mjs")).contains(
                "link: '/docs/guides/testkit-quickstart/'", "link: '/docs/guides/testkit-spring/'");
    }
}
