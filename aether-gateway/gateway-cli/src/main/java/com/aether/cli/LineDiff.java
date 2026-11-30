package com.aether.cli;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

final class LineDiff {

    private LineDiff() {
    }

    static List<String> diff(List<String> before, List<String> after) {
        int[][] common = commonSuffixLengths(before, after);
        return walk(before, after, common, 0, 0).toList();
    }

    private static int[][] commonSuffixLengths(List<String> before, List<String> after) {
        int[][] lengths = new int[before.size() + 1][after.size() + 1];
        IntStream.iterate(before.size() - 1, i -> i >= 0, i -> i - 1).forEach(i ->
                IntStream.iterate(after.size() - 1, j -> j >= 0, j -> j - 1).forEach(j ->
                        lengths[i][j] = before.get(i).equals(after.get(j))
                                ? lengths[i + 1][j + 1] + 1
                                : Math.max(lengths[i + 1][j], lengths[i][j + 1])));
        return lengths;
    }

    private static Stream<String> walk(List<String> before, List<String> after, int[][] common, int i, int j) {
        if (i == before.size()) {
            return after.subList(j, after.size()).stream().map(line -> "+" + line);
        }
        if (j == after.size()) {
            return before.subList(i, before.size()).stream().map(line -> "-" + line);
        }
        if (before.get(i).equals(after.get(j))) {
            return Stream.concat(Stream.of(" " + before.get(i)), walk(before, after, common, i + 1, j + 1));
        }
        if (common[i + 1][j] >= common[i][j + 1]) {
            return Stream.concat(Stream.of("-" + before.get(i)), walk(before, after, common, i + 1, j));
        }
        return Stream.concat(Stream.of("+" + after.get(j)), walk(before, after, common, i, j + 1));
    }
}
