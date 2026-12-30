package com.aether.gateway.core.conventions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Java in the guides an application developer starts from can be
 * copied as it stands. Every block comes, word for word, from a source
 * file in a {@code guide} package of some module's tests, where it is
 * compiled and run, and names the import of every type it uses. Those
 * packages hold no library type, so nothing a reader has to import can be
 * left out unseen.
 */
class GuideExamplesTest {

    private static final Path GUIDES = Path.of("..", "..", "docs");
    private static final Path MODULES = Path.of("..");
    private static final Pattern JAVA_BLOCK = Pattern.compile("(?ms)^```java\\n(.*?)^```$");

    /** Lines without their indentation, blank ones left out; a leading Javadoc comment on the class counts as code. */
    private record Code(List<String> imports, List<String> body) {

        static Code of(String source) {
            List<String> lines = source.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("package ")).toList();
            return new Code(
                    lines.stream().filter(line -> line.startsWith("import ")).toList(),
                    lines.stream().filter(line -> !line.startsWith("import ")).toList());
        }

        boolean contains(Code block) {
            return Collections.indexOfSubList(body, block.body) >= 0;
        }

        boolean uses(String importLine) {
            String name = importLine.replaceAll("^import (static )?|;$", "");
            Pattern word = Pattern.compile("(?<![\\w.])" + Pattern.quote(name.substring(name.lastIndexOf('.') + 1)) + "\\b");
            return body.stream().anyMatch(line -> word.matcher(line).find());
        }
    }

    private static List<Path> guideSources() {
        try (Stream<Path> modules = Files.list(MODULES)) {
            return modules.map(module -> module.resolve("src/test/java")).filter(Files::isDirectory).flatMap(root -> {
                try (Stream<Path> files = Files.walk(root)) {
                    return files.filter(file -> file.toString().endsWith(".java") && file.getParent().endsWith("guide")).toList().stream();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Optional<String> problemWith(Code block, List<Code> sources) {
        List<Code> origins = sources.stream().filter(source -> source.contains(block)).toList();
        if (origins.isEmpty()) {
            return Optional.of("is in no source file of a guide package");
        }
        List<String> missing = origins.getFirst().imports().stream()
                .filter(block::uses).filter(line -> !block.imports().contains(line)).toList();
        List<String> unused = block.imports().stream().filter(line -> !block.uses(line)).toList();
        if (!missing.isEmpty()) {
            return Optional.of("does not show " + missing);
        }
        return unused.isEmpty() ? Optional.empty() : Optional.of("shows imports it does not use: " + unused);
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring-boot-starter.md", "guides/testkit.md", "guides/testkit-quickstart.md"})
    void everyJavaBlockIsTestedCodeWithItsImports(String guide) {
        List<Code> sources = guideSources().stream().map(GuideExamplesTest::read).map(Code::of).toList();
        String page = read(GUIDES.resolve(guide));

        List<String> problems = JAVA_BLOCK.matcher(page).results()
                .flatMap(found -> problemWith(Code.of(found.group(1)), sources)
                        .map(problem -> guide + ":" + page.substring(0, found.start()).lines().count() + " " + problem).stream())
                .toList();

        assertThat(JAVA_BLOCK.matcher(page).results()).isNotEmpty();
        assertThat(problems).isEmpty();
    }

    @Test
    void aBlockThatDiffersOrLeavesAnImportOutIsFound() {
        List<Code> sources = List.of(Code.of("""
                package com.example.guide;
                import java.util.List;
                import java.util.Map;

                class Example {
                    List<String> names = List.of("a");
                }
                """));

        assertThat(problemWith(Code.of("import java.util.List;\n\nList<String> names = List.of(\"a\");"), sources)).isEmpty();
        assertThat(problemWith(Code.of("import java.util.List;\nList<String> names = List.of(\"b\");"), sources)).hasValueSatisfying(
                problem -> assertThat(problem).contains("no source file"));
        assertThat(problemWith(Code.of("List<String> names = List.of(\"a\");"), sources)).hasValueSatisfying(
                problem -> assertThat(problem).contains("does not show").contains("java.util.List").doesNotContain("Map"));
        assertThat(problemWith(Code.of("import java.util.List;\nimport java.util.Map;\nList<String> names = List.of(\"a\");"), sources))
                .hasValueSatisfying(problem -> assertThat(problem).contains("does not use").contains("Map"));
    }
}
