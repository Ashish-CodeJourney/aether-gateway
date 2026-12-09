package com.aether.gateway.core.domain.experiment;

import java.util.Optional;

/**
 * Issue #29: one arm of an A/B route, a named chain route receiving a share of traffic proportional to its weight.
 * An arm may also name a prompt-registry version or alias: a request that sends {@code X-Aether-Prompt} then
 * renders that version of the same prompt, so two arms on one route compare prompt versions.
 */
public record AbArm(String name, String routeAlias, int weight, String promptVersion) {
    public AbArm {
        if (name == null || name.isBlank() || routeAlias == null || routeAlias.isBlank()) {
            throw new IllegalArgumentException("An A/B arm needs a name and a route");
        }
        if (weight < 0) {
            throw new IllegalArgumentException("A/B arm '" + name + "' has a negative weight");
        }
        if (promptVersion != null && promptVersion.isBlank()) {
            promptVersion = null;
        }
    }

    public AbArm(String name, String routeAlias, int weight) {
        this(name, routeAlias, weight, null);
    }

    public Optional<String> prompt() {
        return Optional.ofNullable(promptVersion);
    }

    /** {@code name@alias} or {@code name@version} with this arm's version or alias in place of the client's. */
    public String promptReference(String clientReference) {
        if (promptVersion == null) {
            return clientReference;
        }
        int at = clientReference.indexOf('@');
        String name = at < 0 ? clientReference : clientReference.substring(0, at);
        return name + "@" + promptVersion;
    }
}
