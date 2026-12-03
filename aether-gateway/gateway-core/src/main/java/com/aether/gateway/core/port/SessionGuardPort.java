package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionTotals;

import java.math.BigDecimal;
import java.util.Optional;

public interface SessionGuardPort {

    SessionAdmission admit(String keyId, SessionId sessionId, SessionLimits limits);

    Optional<SessionTotals> recordUsage(String keyId, SessionId sessionId, long tokens, BigDecimal costUsd);

    void releaseTurn(String keyId, SessionId sessionId);
}
