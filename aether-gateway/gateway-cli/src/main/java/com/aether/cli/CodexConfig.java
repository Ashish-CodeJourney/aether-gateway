package com.aether.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

final class CodexConfig {

    static final String PROVIDER_ID = "aether";
    static final String KEY_VARIABLE = "AETHER_API_KEY";
    private static final String PROVIDER_HEADER = "[model_providers." + PROVIDER_ID + "]";
    private static final Pattern HEADER = Pattern.compile("^\\s*\\[\\[?\\s*[^\\[\\]\\s][^\\[\\]]*\\]\\]?\\s*(#.*)?$");
    private static final Pattern SELECTION = Pattern.compile("^\\s*model_provider\\s*=.*");

    private CodexConfig() {
    }

    static Path file(Environment environment) {
        return environment.variable("CODEX_HOME").map(Path::of).orElseGet(() -> environment.home().resolve(".codex"))
                .resolve("config.toml");
    }

    static List<String> merge(List<String> existing, Path source, String baseUrl) {
        validate(existing, source);
        List<String> withoutProvider = withoutSection(existing);
        int firstTable = firstHeader(withoutProvider);
        List<String> top = withoutProvider.subList(0, firstTable);
        List<String> tables = trimTrailingBlanks(withoutProvider.subList(firstTable, withoutProvider.size()));
        return Stream.of(selected(top), tables.isEmpty() ? List.<String>of() : Stream.concat(Stream.of(""), tables.stream()).toList(),
                        List.of("", PROVIDER_HEADER, "name = \"Aether Gateway\"", "base_url = \"" + baseUrl + "\"",
                                "env_key = \"" + KEY_VARIABLE + "\"", "wire_api = \"responses\""))
                .flatMap(List::stream).toList();
    }

    private static List<String> selected(List<String> top) {
        String selection = "model_provider = \"" + PROVIDER_ID + "\"";
        if (top.stream().anyMatch(SELECTION.asPredicate())) {
            return trimTrailingBlanks(top.stream().map(line -> SELECTION.matcher(line).matches() ? selection : line).toList());
        }
        return Stream.concat(trimTrailingBlanks(top).stream(), Stream.of(selection)).toList();
    }

    private static List<String> withoutSection(List<String> lines) {
        int start = IntStream.range(0, lines.size()).filter(i -> lines.get(i).strip().equals(PROVIDER_HEADER)).findFirst().orElse(-1);
        if (start < 0) {
            return lines;
        }
        int end = IntStream.range(start + 1, lines.size()).filter(i -> isHeader(lines.get(i))).findFirst().orElse(lines.size());
        return Stream.concat(lines.subList(0, start).stream(), lines.subList(end, lines.size()).stream()).toList();
    }

    private static int firstHeader(List<String> lines) {
        return IntStream.range(0, lines.size()).filter(i -> isHeader(lines.get(i))).findFirst().orElse(lines.size());
    }

    private static List<String> trimTrailingBlanks(List<String> lines) {
        long blanks = IntStream.iterate(lines.size(), i -> i > 0 && lines.get(i - 1).isBlank(), i -> i - 1).count();
        return lines.subList(0, lines.size() - (int) blanks);
    }

    private static boolean isHeader(String line) {
        return line.stripLeading().startsWith("[");
    }

    private static void validate(List<String> lines, Path source) {
        lines.stream().filter(CodexConfig::isHeader).filter(Predicate.not(HEADER.asPredicate())).findFirst()
                .ifPresent(line -> {
                    throw ClaudeCodeCommands.invalid(source, "malformed table header " + line);
                });
        if (lines.stream().anyMatch(line -> line.contains("\"\"\"") || line.contains("'''"))) {
            throw ClaudeCodeCommands.invalid(source, "it uses multi-line strings, which this command does not edit");
        }
    }
}
