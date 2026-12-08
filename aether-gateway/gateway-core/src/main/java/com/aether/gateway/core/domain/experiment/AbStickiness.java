package com.aether.gateway.core.domain.experiment;

import java.util.Optional;

/** Issue #29: what keeps a caller on the same arm. SESSION falls back to the key when no session id is sent. */
public enum AbStickiness {
    KEY,
    SESSION;

    public String stickyValue(Optional<String> sessionId, String keyIdentity) {
        if (this == SESSION && sessionId.isPresent()) {
            return "session:" + sessionId.get();
        }
        return "key:" + keyIdentity;
    }
}
