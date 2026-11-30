package com.aether.cli;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public record Table(List<String> header, List<List<String>> rows) {

    public Table {
        header = List.copyOf(header);
        rows = rows.stream().map(List::copyOf).toList();
    }

    public static Table of(List<String> header, List<List<String>> rows) {
        return new Table(header, rows);
    }

    public static Table single(String value) {
        return new Table(List.of(), List.of(List.of(value)));
    }

    public String plain() {
        return rows.stream().map(row -> String.join("\t", row) + "\n").collect(Collectors.joining());
    }

    public String human() {
        List<List<String>> all = Stream.concat(header.isEmpty() ? Stream.empty() : Stream.of(header), rows.stream()).toList();
        int columns = all.stream().mapToInt(List::size).max().orElse(0);
        List<Integer> widths = IntStream.range(0, columns)
                .mapToObj(column -> all.stream().mapToInt(row -> cell(row, column).length()).max().orElse(0))
                .toList();
        return all.stream().map(row -> line(row, widths) + "\n").collect(Collectors.joining());
    }

    private static String line(List<String> row, List<Integer> widths) {
        return IntStream.range(0, row.size())
                .mapToObj(column -> column == row.size() - 1 ? row.get(column) : pad(row.get(column), widths.get(column) + 2))
                .collect(Collectors.joining())
                .stripTrailing();
    }

    private static String pad(String value, int width) {
        return value + " ".repeat(width - value.length());
    }

    private static String cell(List<String> row, int column) {
        return column < row.size() ? row.get(column) : "";
    }
}
