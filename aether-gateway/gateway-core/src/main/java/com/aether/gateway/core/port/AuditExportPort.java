package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.RequestContent;

public interface AuditExportPort {

    AuditExportPort NOOP = (entry, content) -> { };

    void export(RequestLogEntry entry, RequestContent content);
}
