package com.aether.gateway.testkit.cassette;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** The fields in which a received request differs from a recorded one, by path. */
final class RequestDiff {

    private static final Object ABSENT = new Object();
    private static final int SHOWN = 200;
    private static final int CONTEXT = 60;

    record Difference(String path, Object recorded, Object received) {

        List<String> lines(UnaryOperator<String> masking) {
            String was = masking.apply(render(recorded));
            String is = masking.apply(render(received));
            int from = Math.max(was.length(), is.length()) <= SHOWN ? 0 : Math.max(0, firstDifference(was, is) - CONTEXT);
            return List.of("  " + path, "    recorded: " + window(was, from), "    received: " + window(is, from));
        }

        /** True for a difference in what was asked, as opposed to how: the messages of a chat, the inputs of an embedding. */
        boolean inPrompt() {
            return path.startsWith("messages") || path.startsWith("inputs");
        }

        /** Between 0 and 1: how much of the longer text is not shared at either end; 1 for anything that is not two strings. */
        double distance() {
            if (!(recorded instanceof String was) || !(received instanceof String is)) {
                return 1;
            }
            int longer = Math.max(was.length(), is.length());
            int prefix = firstDifference(was, is);
            int suffix = 0;
            while (suffix < Math.min(was.length(), is.length()) - prefix
                    && was.charAt(was.length() - 1 - suffix) == is.charAt(is.length() - 1 - suffix)) {
                suffix++;
            }
            return longer == 0 ? 0 : 1 - (double) (prefix + suffix) / longer;
        }

        private static String render(Object value) {
            return value == ABSENT ? "(absent)" : Json.compact(value);
        }

        private static int firstDifference(String a, String b) {
            int shared = Math.min(a.length(), b.length());
            int index = 0;
            while (index < shared && a.charAt(index) == b.charAt(index)) {
                index++;
            }
            return index;
        }

        private static String window(String text, int from) {
            if (from >= text.length()) {
                return from == 0 ? text : "...";
            }
            int to = Math.min(text.length(), from + SHOWN);
            return (from > 0 ? "..." : "") + text.substring(from, to) + (to < text.length() ? "..." : "");
        }
    }

    private RequestDiff() {
    }

    static List<Difference> between(Object recorded, Object received) {
        List<Difference> differences = new ArrayList<>();
        compare("", recorded, received, differences);
        return List.copyOf(differences);
    }

    static Difference of(String path, Object recorded, Object received) {
        return new Difference(path, recorded, received);
    }

    static String describe(List<Difference> differences, UnaryOperator<String> masking) {
        return differences.stream().flatMap(difference -> difference.lines(masking).stream()).collect(Collectors.joining("\n"));
    }

    private static void compare(String path, Object recorded, Object received, List<Difference> differences) {
        if (recorded instanceof Map<?, ?> was && received instanceof Map<?, ?> is) {
            Set<Object> keys = new LinkedHashSet<>(was.keySet());
            keys.addAll(is.keySet());
            keys.forEach(key -> compare(path.isEmpty() ? key.toString() : path + "." + key,
                    was.containsKey(key) ? was.get(key) : ABSENT, is.containsKey(key) ? is.get(key) : ABSENT, differences));
            return;
        }
        if (recorded instanceof List<?> was && received instanceof List<?> is) {
            for (int index = 0; index < Math.max(was.size(), is.size()); index++) {
                compare(path + "[" + index + "]", index < was.size() ? was.get(index) : ABSENT, index < is.size() ? is.get(index) : ABSENT,
                        differences);
            }
            return;
        }
        if (!Objects.equals(recorded, received)) {
            differences.add(new Difference(path, recorded, received));
        }
    }
}
