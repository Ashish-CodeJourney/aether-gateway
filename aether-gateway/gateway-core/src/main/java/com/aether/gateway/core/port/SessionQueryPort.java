package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionSummary;

import java.util.List;
import java.util.UUID;

public interface SessionQueryPort {

    List<SessionSummary> sessions(UUID apiKeyId, int limit);

    List<RequestLogEntry> timeline(UUID apiKeyId, String sessionId);
}
