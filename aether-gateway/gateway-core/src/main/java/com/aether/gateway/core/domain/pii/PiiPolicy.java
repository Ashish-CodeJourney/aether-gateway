package com.aether.gateway.core.domain.pii;

import java.util.EnumSet;
import java.util.Set;

public record PiiPolicy(PiiMode mode, Set<PiiCategory> categories) {

    public static final PiiPolicy OFF = of(PiiMode.OFF);

    public PiiPolicy {
        categories = Set.copyOf(categories);
    }

    public static PiiPolicy of(PiiMode mode) {
        return new PiiPolicy(mode, EnumSet.allOf(PiiCategory.class));
    }

    public boolean active() {
        return mode != PiiMode.OFF && !categories.isEmpty();
    }
}
