package com.aether.gateway.core.domain.pii;

public record PiiMatch(PiiCategory category, int start, int end, String value) {

    boolean overlaps(PiiMatch other) {
        return start < other.end && other.start < end;
    }

    int length() {
        return end - start;
    }
}
