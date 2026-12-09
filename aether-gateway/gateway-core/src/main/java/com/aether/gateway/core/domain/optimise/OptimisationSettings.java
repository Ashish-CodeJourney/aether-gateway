package com.aether.gateway.core.domain.optimise;

/**
 * Issue #113: a route's opt-in cost optimisations. Every step is off by default.
 * {@code outputCap} is the {@code max_tokens} applied when the client sent none;
 * {@code compactToolSchemasAboveBytes} is the size above which a tool definition
 * loses its schema descriptions and examples.
 */
public record OptimisationSettings(Integer outputCap, boolean whitespace, boolean dedupeSystem, Integer compactToolSchemasAboveBytes) {

    public static final OptimisationSettings OFF = new OptimisationSettings(null, false, false, null);

    public OptimisationSettings {
        if (outputCap != null && outputCap < 1) {
            throw new IllegalArgumentException("optimise.output_cap must be at least 1 (got " + outputCap + ")");
        }
        if (compactToolSchemasAboveBytes != null && compactToolSchemasAboveBytes < 0) {
            throw new IllegalArgumentException(
                    "optimise.compact_tool_schemas must not be negative (got " + compactToolSchemasAboveBytes + ")");
        }
    }

    public boolean isOff() {
        return equals(OFF);
    }
}
