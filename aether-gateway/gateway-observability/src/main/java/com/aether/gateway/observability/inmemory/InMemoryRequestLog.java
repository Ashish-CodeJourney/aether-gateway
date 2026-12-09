package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.SessionQueryPort;
import com.aether.gateway.core.port.TierSavingsQueryPort;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.UsageAggregator;

import java.util.Optional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ADR-010 lite mode: the request log as a bounded ring buffer in process
 * memory. Once full, every new entry drops the oldest, so the request
 * explorer and {@code /admin/usage} only ever see the most recent
 * {@code capacity} requests, and nothing survives a restart. Logging is
 * a constant-time append under a short lock, so it never holds up the
 * request it describes (F6.2).
 */
public class InMemoryRequestLog implements RequestLogPort, RequestLogQueryPort, UsageQueryPort, SessionQueryPort, TierSavingsQueryPort,
        com.aether.gateway.core.port.AbArmStatsQueryPort {

    private static final Comparator<RequestLogCursor> NEWEST_FIRST = Comparator
            .comparing(RequestLogCursor::createdAt)
            .thenComparing(c -> c.id().toString())
            .reversed();

    private final int capacity;
    private final Deque<RequestLogEntry> entries;

    public InMemoryRequestLog(int capacity) {
        this.capacity = capacity;
        this.entries = new ArrayDeque<>(capacity);
    }

    @Override
    public synchronized void log(RequestLogEntry entry) {
        if (entries.size() == capacity) {
            entries.removeFirst();
        }
        entries.addLast(entry);
    }

    private synchronized List<RequestLogEntry> snapshot() {
        return List.copyOf(entries);
    }

    @Override
    public List<RequestLogEntry> olderThan(RequestLogCursor cursor, int limit) {
        return newestFirst().filter(e -> NEWEST_FIRST.compare(cursorOf(e), cursor) > 0).limit(limit).toList();
    }

    @Override
    public List<RequestLogEntry> recent(int limit) {
        return newestFirst().limit(limit).toList();
    }

    private Stream<RequestLogEntry> newestFirst() {
        return snapshot().stream().sorted(Comparator.comparing(InMemoryRequestLog::cursorOf, NEWEST_FIRST));
    }

    private static RequestLogCursor cursorOf(RequestLogEntry entry) {
        return new RequestLogCursor(entry.createdAt(), entry.id());
    }

    @Override
    public List<UsageAggregate> query(Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId) {
        return UsageAggregator.aggregate(snapshot(), from, to, groupBy, apiKeyId);
    }

    @Override
    public List<com.aether.gateway.core.domain.experiment.ArmStats> abArmStats() {
        return com.aether.gateway.core.domain.experiment.ArmStats.totalsOf(snapshot());
    }

    @Override
    public List<TierSavingsLedger.RouteSavings> tierSavingsByRoute() {
        return TierSavingsLedger.totalsOf(snapshot());
    }

    @Override
    public List<SessionSummary> sessions(UUID apiKeyId, int limit) {
        return snapshot().stream()
                .filter(e -> apiKeyId.equals(e.apiKeyId()) && e.sessionId() != null)
                .collect(Collectors.groupingBy(RequestLogEntry::sessionId))
                .entrySet().stream()
                .map(session -> summarise(session.getKey(), session.getValue()))
                .sorted(Comparator.comparing(SessionSummary::lastActivityAt).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public List<RequestLogEntry> timeline(UUID apiKeyId, String sessionId) {
        return snapshot().stream()
                .filter(e -> apiKeyId.equals(e.apiKeyId()) && sessionId.equals(e.sessionId()))
                .sorted(Comparator.comparing(RequestLogEntry::createdAt))
                .toList();
    }

    private static SessionSummary summarise(String sessionId, List<RequestLogEntry> turns) {
        return new SessionSummary(
                sessionId,
                turns.size(),
                turns.stream().mapToLong(e -> Objects.requireNonNullElse(e.inputTokens(), 0)).sum(),
                turns.stream().mapToLong(e -> Objects.requireNonNullElse(e.outputTokens(), 0)).sum(),
                sum(turns, RequestLogEntry::costUsd),
                turns.stream().map(RequestLogEntry::createdAt).min(Comparator.naturalOrder()).orElseThrow(),
                turns.stream().map(RequestLogEntry::createdAt).max(Comparator.naturalOrder()).orElseThrow());
    }

    private static BigDecimal sum(List<RequestLogEntry> group, Function<RequestLogEntry, BigDecimal> amount) {
        return group.stream().map(amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
