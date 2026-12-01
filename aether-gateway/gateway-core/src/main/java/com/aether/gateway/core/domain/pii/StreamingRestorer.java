package com.aether.gateway.core.domain.pii;

import java.util.regex.Pattern;

public record StreamingRestorer(PiiVault vault, String pending) {

    static final int MAX_PLACEHOLDER_LENGTH = 48;
    private static final Pattern PLACEHOLDER_PREFIX = Pattern.compile("\\[[A-Z0-9_]*");

    public record Step(String emitted, StreamingRestorer next) {
    }

    public static StreamingRestorer of(PiiVault vault) {
        return new StreamingRestorer(vault, "");
    }

    public Step accept(String delta) {
        String combined = pending + (delta == null ? "" : delta);
        if (vault.isEmpty()) {
            return new Step(combined, this);
        }
        int heldFrom = heldFrom(combined);
        return new Step(vault.restore(combined.substring(0, heldFrom)), new StreamingRestorer(vault, combined.substring(heldFrom)));
    }

    public String flush() {
        return vault.restore(pending);
    }

    private static int heldFrom(String text) {
        int bracket = text.lastIndexOf('[');
        if (bracket < 0) {
            return text.length();
        }
        String tail = text.substring(bracket);
        boolean couldBePlaceholder = tail.length() <= MAX_PLACEHOLDER_LENGTH && PLACEHOLDER_PREFIX.matcher(tail).matches();
        return couldBePlaceholder ? bracket : text.length();
    }
}
