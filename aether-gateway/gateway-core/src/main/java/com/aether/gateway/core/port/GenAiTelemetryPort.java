package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.GenAiOperation;

public interface GenAiTelemetryPort {

    GenAiTelemetryPort NOOP = operation -> {
    };

    void record(GenAiOperation operation);
}
