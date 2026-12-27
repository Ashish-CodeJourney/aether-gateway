package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;

import java.util.List;

/** Reads request log rows, newest first, for the console's request explorer screen. */
public interface RequestLogQueryPort {
    List<RequestLogEntry> recent(int limit);

    List<RequestLogEntry> olderThan(RequestLogCursor cursor, int limit);
}
