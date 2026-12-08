package com.aether.gateway.core.domain.experiment;

import java.util.HashSet;
import java.util.List;

/** Issue #29: an A/B route's arms and its stickiness. */
public record AbPolicy(List<AbArm> arms, AbStickiness stickiness) {
    public AbPolicy {
        arms = List.copyOf(arms);
        if (arms.size() < 2) {
            throw new IllegalArgumentException("An A/B route needs at least two arms");
        }
        if (new HashSet<>(arms.stream().map(AbArm::name).toList()).size() != arms.size()) {
            throw new IllegalArgumentException("A/B arm names must be unique");
        }
        if (totalWeight(arms) <= 0) {
            throw new IllegalArgumentException("A/B arms need a positive total weight");
        }
        if (stickiness == null) {
            stickiness = AbStickiness.KEY;
        }
    }

    public int totalWeight() {
        return totalWeight(arms);
    }

    private static int totalWeight(List<AbArm> arms) {
        return arms.stream().mapToInt(AbArm::weight).sum();
    }
}
