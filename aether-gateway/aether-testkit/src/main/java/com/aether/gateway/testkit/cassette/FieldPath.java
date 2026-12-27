package com.aether.gateway.testkit.cassette;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A path to a field of a cassette's JSON, as written by a user:
 * {@code temperature}, {@code messages[0].content},
 * {@code messages[*].attachments[*].data}. {@code [*]} stands for every
 * element of a list.
 */
final class FieldPath {

    private sealed interface Step {
        record Key(String name) implements Step {
        }

        record Index(int index) implements Step {
        }

        record Every() implements Step {
        }
    }

    /** One place in a JSON tree a path leads to. */
    record Location(Object container, Object key) {

        @SuppressWarnings("unchecked")
        Object value() {
            return container instanceof Map<?, ?> map ? map.get(key) : ((List<Object>) container).get((Integer) key);
        }

        @SuppressWarnings("unchecked")
        void set(Object value) {
            if (container instanceof Map<?, ?>) {
                ((Map<String, Object>) container).put((String) key, value);
            } else {
                ((List<Object>) container).set((Integer) key, value);
            }
        }

        /** Takes the value away: a member is removed, a list element is replaced so the others keep their positions. */
        void blank(String marker) {
            if (container instanceof Map<?, ?> map) {
                map.remove(key);
            } else {
                set(marker);
            }
        }
    }

    private static final String NAME = "[^.\\[\\]\\s]+";
    private static final String INDEXES = "(?:\\[(?:\\*|\\d+)])*";
    private static final Pattern WHOLE = Pattern.compile(NAME + INDEXES + "(?:\\." + NAME + INDEXES + ")*");
    private static final Pattern STEP = Pattern.compile("(" + NAME + ")|\\[(\\*|\\d+)]");

    private final String text;
    private final List<Step> steps;

    private FieldPath(String text, List<Step> steps) {
        this.text = text;
        this.steps = steps;
    }

    static FieldPath parse(String text) {
        if (text == null || !WHOLE.matcher(text).matches()) {
            throw new IllegalArgumentException("Invalid field path \"" + text + "\": write a field name, then .field, [3] or [*] for each step, "
                    + "as in messages[*].content.");
        }
        List<Step> steps = new ArrayList<>();
        Matcher step = STEP.matcher(text);
        while (step.find()) {
            if (step.group(1) != null) {
                steps.add(new Step.Key(step.group(1)));
            } else {
                steps.add(step.group(2).equals("*") ? new Step.Every() : new Step.Index(Integer.parseInt(step.group(2))));
            }
        }
        return new FieldPath(text, List.copyOf(steps));
    }

    /** The name the path starts with. */
    String root() {
        return ((Step.Key) steps.get(0)).name();
    }

    /** The same path without its first name, for a tree rooted one level down; empty when the path is only that name. */
    java.util.Optional<FieldPath> belowRoot() {
        return steps.size() == 1 ? java.util.Optional.empty() : java.util.Optional.of(new FieldPath(text, steps.subList(1, steps.size())));
    }

    boolean startsWithIndex() {
        return !(steps.get(0) instanceof Step.Key);
    }

    /** Visits every place in the tree this path leads to; a path that leads nowhere visits nothing. */
    void forEach(Object tree, Consumer<Location> visitor) {
        visit(tree, 0, visitor);
    }

    private void visit(Object node, int depth, Consumer<Location> visitor) {
        boolean last = depth == steps.size() - 1;
        switch (steps.get(depth)) {
            case Step.Key key -> {
                if (node instanceof Map<?, ?> map && map.containsKey(key.name())) {
                    descend(new Location(map, key.name()), last, depth, visitor);
                }
            }
            case Step.Index index -> {
                if (node instanceof List<?> list && index.index() < list.size()) {
                    descend(new Location(list, index.index()), last, depth, visitor);
                }
            }
            case Step.Every every -> {
                if (node instanceof List<?> list) {
                    for (int index = 0; index < list.size(); index++) {
                        descend(new Location(list, index), last, depth, visitor);
                    }
                }
            }
        }
    }

    private void descend(Location location, boolean last, int depth, Consumer<Location> visitor) {
        if (last) {
            visitor.accept(location);
        } else {
            visit(location.value(), depth + 1, visitor);
        }
    }

    @Override
    public String toString() {
        return text;
    }
}
