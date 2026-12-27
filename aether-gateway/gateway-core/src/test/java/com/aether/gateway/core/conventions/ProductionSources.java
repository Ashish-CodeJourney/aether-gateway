package com.aether.gateway.core.conventions;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the production Java sources of every module as text, so a test
 * can look at what a user is shown (string literals) and at what is
 * published as documentation (Javadoc), and at nothing else: ordinary
 * comments are skipped.
 */
final class ProductionSources {

    /** One piece of text found in a source file: a string literal, a text block or a Javadoc comment. */
    record Text(Path file, int line, String text) {

        @Override
        public String toString() {
            return file + ":" + line + ": " + text.strip().lines().findFirst().orElse("");
        }
    }

    private static final Path MODULES = Path.of("..");

    private static final int COMMENT_OR_CHAR = 0;
    private static final int TEXT_BLOCK = 1;
    private static final int STRING = 2;

    private static final Pattern TOKEN = Pattern.compile(
            "//[^\\n]*"
                    + "|/\\*.*?\\*/"
                    + "|\"\"\"(.*?)(?<!\\\\)\"\"\""
                    + "|\"((?:\\\\.|[^\"\\\\\\n])*)\""
                    + "|'(?:\\\\.|[^'\\\\])+'",
            Pattern.DOTALL);

    private ProductionSources() {
    }

    /** Every {@code src/main/java} file of every module of the build. */
    static List<Path> javaFiles() {
        try (Stream<Path> modules = Files.list(MODULES)) {
            return modules.map(module -> module.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .flatMap(ProductionSources::javaFilesUnder)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Path> javaFilesIn(String module, String... packagePath) {
        Path root = MODULES.resolve(module).resolve("src/main/java").resolve(String.join("/", packagePath));
        return javaFilesUnder(root).sorted().toList();
    }

    private static Stream<Path> javaFilesUnder(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(".java")).toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Text> stringLiteralsOf(Path file) {
        return stringLiterals(file, read(file));
    }

    static List<Text> javadocOf(Path file) {
        return javadoc(file, read(file));
    }

    static List<Text> stringLiterals(Path file, String source) {
        return TOKEN.matcher(source).results()
                .filter(token -> kindOf(token) != COMMENT_OR_CHAR)
                .map(token -> new Text(file, lineOf(source, token.start()), token.group(kindOf(token))))
                .toList();
    }

    static List<Text> javadoc(Path file, String source) {
        return TOKEN.matcher(source).results()
                .filter(token -> token.group().startsWith("/**"))
                .map(token -> new Text(file, lineOf(source, token.start()), token.group()))
                .toList();
    }

    private static int kindOf(MatchResult token) {
        if (token.group(TEXT_BLOCK) != null) {
            return TEXT_BLOCK;
        }
        return token.group(STRING) != null ? STRING : COMMENT_OR_CHAR;
    }

    private static int lineOf(String source, int offset) {
        return (int) source.substring(0, offset).chars().filter(character -> character == '\n').count() + 1;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
