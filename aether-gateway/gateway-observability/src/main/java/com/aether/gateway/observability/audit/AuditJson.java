package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.audit.AuditRecord;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class AuditJson {

    private static final ObjectMapper JSON = new ObjectMapper();

    private AuditJson() {
    }

    public static String line(AuditRecord record) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("type", "request");
        fields.put("id", Objects.toString(record.id(), null));
        fields.put("timestamp", Objects.toString(record.timestamp(), null));
        fields.put("apiKeyId", Objects.toString(record.apiKeyId(), null));
        fields.put("route", record.route());
        fields.put("provider", record.provider());
        fields.put("model", record.model());
        fields.put("streamed", record.streamed());
        fields.put("cacheStatus", record.cacheStatus());
        fields.put("inputTokens", record.inputTokens());
        fields.put("outputTokens", record.outputTokens());
        fields.put("costUsd", record.costUsd());
        fields.put("savedUsd", record.savedUsd());
        fields.put("totalMs", record.totalMs());
        fields.put("attemptCount", record.attemptCount());
        fields.put("failoverChain", record.failoverChain());
        fields.put("status", record.status());
        fields.put("errorCode", record.errorCode());
        fields.put("sessionId", record.sessionId());
        if (record.prompt() != null) {
            fields.put("prompt", record.prompt());
        }
        if (record.response() != null) {
            fields.put("response", record.response());
        }
        return JSON.writeValueAsString(fields);
    }
}
