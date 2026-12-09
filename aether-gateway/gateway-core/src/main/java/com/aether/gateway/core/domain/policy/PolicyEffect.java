package com.aether.gateway.core.domain.policy;

/** Issue #32: allow and deny end evaluation; force sets request parameters and evaluation continues. */
public enum PolicyEffect {
    ALLOW,
    DENY,
    FORCE
}
