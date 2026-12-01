package com.aether.gateway.core.domain.pii;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class PiiRedactor {

    private PiiRedactor() {
    }

    public static Redaction redact(List<String> texts, Set<PiiCategory> categories) {
        Set<String> reserved = texts.stream()
                .flatMap(text -> PiiVault.PLACEHOLDER.matcher(text).results().map(result -> result.group()))
                .collect(Collectors.toUnmodifiableSet());
        Numbering numbering = new Numbering(reserved);
        Map<PiiCategory, Long> detections = new EnumMap<>(PiiCategory.class);
        List<String> redacted = texts.stream()
                .map(text -> redactOne(text, PiiDetector.detect(text, categories), numbering, detections))
                .toList();
        return new Redaction(redacted, new PiiVault(numbering.originals()), detections);
    }

    private static String redactOne(String text, List<PiiMatch> matches, Numbering numbering, Map<PiiCategory, Long> detections) {
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        for (PiiMatch match : matches) {
            out.append(text, cursor, match.start()).append(numbering.placeholderFor(match));
            detections.merge(match.category(), 1L, Long::sum);
            cursor = match.end();
        }
        return out.append(text.substring(cursor)).toString();
    }

    private static final class Numbering {
        private final Set<String> reserved;
        private final Map<String, String> placeholderByValue = new LinkedHashMap<>();
        private final Map<PiiCategory, Integer> lastIndex = new EnumMap<>(PiiCategory.class);

        Numbering(Set<String> reserved) {
            this.reserved = reserved;
        }

        String placeholderFor(PiiMatch match) {
            return placeholderByValue.computeIfAbsent(match.value(), value -> nextPlaceholder(match.category()));
        }

        private String nextPlaceholder(PiiCategory category) {
            int index = lastIndex.getOrDefault(category, 0) + 1;
            while (reserved.contains(label(category, index))) {
                index++;
            }
            lastIndex.put(category, index);
            return label(category, index);
        }

        private static String label(PiiCategory category, int index) {
            return "[" + category.name() + "_" + index + "]";
        }

        Map<String, String> originals() {
            Map<String, String> originals = new HashMap<>();
            placeholderByValue.forEach((value, placeholder) -> originals.put(placeholder, value));
            return originals;
        }
    }
}
