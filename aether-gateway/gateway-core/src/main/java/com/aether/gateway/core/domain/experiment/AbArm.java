package com.aether.gateway.core.domain.experiment;

/** Issue #29: one arm of an A/B route, a named chain route receiving a share of traffic proportional to its weight. */
public record AbArm(String name, String routeAlias, int weight) {
    public AbArm {
        if (name == null || name.isBlank() || routeAlias == null || routeAlias.isBlank()) {
            throw new IllegalArgumentException("An A/B arm needs a name and a route");
        }
        if (weight < 0) {
            throw new IllegalArgumentException("A/B arm '" + name + "' has a negative weight");
        }
    }
}
