package com.aether.gateway.core.domain.tiering;

/** ACTIVE acts on the classifier's choice; SHADOW only records it and keeps every request on the strong tier. */
public enum TierMode {
    ACTIVE,
    SHADOW
}
