package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.SessionLimits;

public interface SessionLimitsPort {

    SessionLimits limitsFor(String keyId);

    void update(String keyId, SessionLimits limits);
}
