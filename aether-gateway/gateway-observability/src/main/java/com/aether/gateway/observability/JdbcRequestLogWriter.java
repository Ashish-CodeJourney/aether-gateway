package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogEntry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The request log in Postgres. {@link #log} returns at once; the rows are
 * written in the background, many with each insert, as
 * {@link QueuedRequestLog} describes. When the queue is full the newest
 * rows are dropped and counted, those already in it are kept.
 */
public class JdbcRequestLogWriter extends QueuedRequestLog {

    /** With the queue's default settings, and metrics nobody sees. */
    public JdbcRequestLogWriter(JdbcClient jdbcClient) {
        this(jdbcClient, RequestLogQueueSettings.DEFAULTS, new SimpleMeterRegistry());
    }

    public JdbcRequestLogWriter(JdbcClient jdbcClient, RequestLogQueueSettings settings, MeterRegistry registry) {
        super(new PostgresRows(jdbcClient), settings, registry);
    }

    /** Same as {@link #close}. */
    public void shutdown() {
        close();
    }

    /** Each batch is one insert statement, and so a transaction of its own. */
    private record PostgresRows(JdbcClient jdbcClient) implements RequestLogBatchStore {

        private static final List<String> COLUMNS = List.of(
                "id", "api_key_id", "trace_id", "route_alias", "provider", "model",
                "prompt_id", "prompt_version", "streamed", "cache_outcome", "similarity",
                "input_tokens", "output_tokens", "cost_usd", "saved_usd",
                "ttfb_ms", "total_ms", "attempt_count", "failover_chain",
                "status", "error_code", "created_at", "session_id", "tool_calls", "tier", "tier_classified", "ab_arm",
                "customer_id", "feature_id", "tier_savings_usd", "tool_result_flags", "linked_request_id");
        private static final String ONE_ROW = "(" + String.join(",", Collections.nCopies(COLUMNS.size(), "?")) + ")";

        /**
         * Classes of SQLSTATE that say something of the database and
         * nothing of the rows: connection, read-only (a standby), login,
         * deadlock, resources, locks, shutdown, input and output.
         */
        private static final Set<String> UNAVAILABLE = Set.of("08", "25", "28", "40", "53", "55", "57", "58");

        /** A batch whose commit was not confirmed is written again: the rows that are there already are left alone. */
        @Override
        public void write(List<RequestLogEntry> rows) {
            jdbcClient.sql("INSERT INTO request_log (" + String.join(", ", COLUMNS) + ") VALUES "
                            + String.join(",", Collections.nCopies(rows.size(), ONE_ROW))
                            + " ON CONFLICT (id, created_at) DO NOTHING")
                    .params(rows.stream().flatMap(PostgresRows::values).toList())
                    .update();
        }

        @Override
        public boolean isUnavailable(Throwable failure) {
            return Stream.iterate(failure, cause -> cause != null, Throwable::getCause).anyMatch(cause -> switch (cause) {
                case CannotGetJdbcConnectionException noConnection -> true;
                case SQLTransientConnectionException noConnection -> true;
                case SQLNonTransientConnectionException noConnection -> true;
                case SQLRecoverableException lostConnection -> true;
                case SQLException e -> e.getSQLState() != null && e.getSQLState().length() == 5
                        && UNAVAILABLE.contains(e.getSQLState().substring(0, 2));
                default -> false;
            });
        }

        private static Stream<Object> values(RequestLogEntry entry) {
            return Arrays.stream(new Object[] {
                    entry.id(), entry.apiKeyId(), entry.traceId(), entry.routeAlias(), entry.provider(), entry.model(),
                    entry.promptId(), entry.promptVersion(), entry.streamed(), entry.cacheOutcome(), entry.similarity(),
                    entry.inputTokens(), entry.outputTokens(), entry.costUsd(), entry.savedUsd(),
                    entry.ttfbMs(), entry.totalMs(), entry.attemptCount(), entry.failoverChain().toArray(new String[0]),
                    entry.status(), entry.errorCode(), Timestamp.from(entry.createdAt()), entry.sessionId(),
                    entry.toolCalls().toArray(new String[0]), entry.tier(), entry.tierClassified(), entry.abArm(),
                    entry.customerId(), entry.featureId(), entry.tierSavingsUsd(),
                    entry.toolResultFlags().toArray(new String[0]), entry.linkedRequestId()}).map(PostgresRows::withoutNul);
        }

        /** Postgres takes any character in a text but this one, and clients name some of what is logged. */
        private static Object withoutNul(Object value) {
            return switch (value) {
                case String text -> text.replace("\u0000", "");
                case String[] texts -> Arrays.stream(texts).map(text -> text.replace("\u0000", "")).toArray(String[]::new);
                case null, default -> value;
            };
        }
    }
}
