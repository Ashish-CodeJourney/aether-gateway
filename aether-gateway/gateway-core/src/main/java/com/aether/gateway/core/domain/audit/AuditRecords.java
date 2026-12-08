package com.aether.gateway.core.domain.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiRedactor;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

public final class AuditRecords {

    private AuditRecords() {
    }

    public static AuditRecord of(RequestLogEntry entry, RequestContent content, BodyCapture capture) {
        RequestContent bodies = capture.appliesTo(entry.apiKeyId()) ? redacted(content) : RequestContent.NONE;
        return new AuditRecord(
                entry.id(), entry.createdAt(), entry.apiKeyId(), entry.routeAlias(), entry.provider(), entry.model(),
                entry.streamed(), entry.cacheOutcome(), entry.inputTokens(), entry.outputTokens(),
                entry.costUsd(), entry.savedUsd(), entry.totalMs(), entry.attemptCount(), entry.failoverChain(),
                entry.status(), entry.errorCode(), entry.sessionId(), bodies.prompt(), bodies.response());
    }

    private static RequestContent redacted(RequestContent content) {
        List<String> present = List.of(
                Objects.requireNonNullElse(content.prompt(), ""),
                Objects.requireNonNullElse(content.response(), ""));
        List<String> texts = PiiRedactor.redact(present, EnumSet.allOf(PiiCategory.class)).texts();
        return new RequestContent(
                content.prompt() == null ? null : texts.get(0),
                content.response() == null ? null : texts.get(1));
    }
}
