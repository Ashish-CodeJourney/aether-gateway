package com.aether.gateway.cache.sqlite;

import com.aether.gateway.core.domain.CacheBypassRule;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheKey;
import com.aether.gateway.core.domain.CacheMatching;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Optional;

public class SqliteExactMatchCache implements CachePort {

    private static final String NEXT_USE = "(SELECT coalesce(max(last_used), 0) + 1 FROM cache_entry)";

    private final SqliteDatabase database;
    private final int maxEntries;
    private final long maxBytes;
    private final InstantSource clock;

    public SqliteExactMatchCache(SqliteDatabase database, int maxEntries, long maxBytes, InstantSource clock) {
        this.database = database;
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.clock = clock;
    }

    @Override
    public CacheDecision lookup(String namespace, ChatCompletionRequest request, CacheMatching matching, boolean noCacheHeaderPresent) {
        Optional<String> bypass = CacheBypassRule.bypassReason(request, noCacheHeaderPresent);
        if (bypass.isPresent()) {
            return new CacheDecision.Bypass(bypass.get());
        }
        String exactHash = CacheKey.exactHash(request);
        return database.write(c -> liveResponse(c, namespace, exactHash))
                .<CacheDecision>map(body -> new CacheDecision.ExactHit(exactHash, body))
                .orElseGet(CacheDecision.Miss::new);
    }

    private Optional<String> liveResponse(Connection c, String namespace, String exactHash) throws SQLException {
        long now = clock.instant().toEpochMilli();
        try (PreparedStatement touch = c.prepareStatement(
                "UPDATE cache_entry SET last_used = " + NEXT_USE + " WHERE namespace = ? AND exact_hash = ? AND expires_at > ?")) {
            touch.setString(1, namespace);
            touch.setString(2, exactHash);
            touch.setLong(3, now);
            if (touch.executeUpdate() == 0) {
                deleteExpired(c, now);
                return Optional.empty();
            }
        }
        try (PreparedStatement select = c.prepareStatement(
                "SELECT response_body FROM cache_entry WHERE namespace = ? AND exact_hash = ?")) {
            select.setString(1, namespace);
            select.setString(2, exactHash);
            try (ResultSet rs = select.executeQuery()) {
                rs.next();
                return Optional.of(rs.getString(1));
            }
        }
    }

    @Override
    public void store(String namespace, ChatCompletionRequest request, String responseBodyJson, Duration ttl, CacheMatching matching) {
        long bytes = responseBodyJson.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > maxBytes) {
            return;
        }
        database.write(c -> {
            try (PreparedStatement upsert = c.prepareStatement("""
                    INSERT OR REPLACE INTO cache_entry (namespace, exact_hash, model, response_body, bytes, expires_at, last_used)
                    VALUES (?, ?, ?, ?, ?, ?, %s)
                    """.formatted(NEXT_USE))) {
                upsert.setString(1, namespace);
                upsert.setString(2, CacheKey.exactHash(request));
                upsert.setString(3, request.model());
                upsert.setString(4, responseBodyJson);
                upsert.setLong(5, bytes);
                upsert.setLong(6, clock.instant().plus(ttl).toEpochMilli());
                upsert.executeUpdate();
            }
            evictLeastRecentlyUsedBeyondCaps(c);
            return null;
        });
    }

    private void evictLeastRecentlyUsedBeyondCaps(Connection c) throws SQLException {
        try (PreparedStatement evict = c.prepareStatement("""
                DELETE FROM cache_entry WHERE last_used IN (
                    SELECT last_used FROM (
                        SELECT last_used,
                               count(*) OVER newer_first AS entries_up_to_here,
                               sum(bytes) OVER newer_first AS bytes_up_to_here
                        FROM cache_entry
                        WINDOW newer_first AS (ORDER BY last_used DESC ROWS UNBOUNDED PRECEDING)
                    ) WHERE entries_up_to_here > ? OR bytes_up_to_here > ?
                )
                """)) {
            evict.setInt(1, maxEntries);
            evict.setLong(2, maxBytes);
            evict.executeUpdate();
        }
    }

    private static void deleteExpired(Connection c, long now) throws SQLException {
        try (PreparedStatement delete = c.prepareStatement("DELETE FROM cache_entry WHERE expires_at <= ?")) {
            delete.setLong(1, now);
            delete.executeUpdate();
        }
    }

    @Override
    public long invalidateByPrefix(String namespace, String keyPrefix) {
        return database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement(
                    "DELETE FROM cache_entry WHERE namespace = ? AND substr(model, 1, length(?)) = ?")) {
                delete.setString(1, namespace);
                delete.setString(2, keyPrefix);
                delete.setString(3, keyPrefix);
                return (long) delete.executeUpdate();
            }
        });
    }

    @Override
    public long countEntries(String namespace) {
        return database.read(c -> {
            try (PreparedStatement count = c.prepareStatement(
                    "SELECT count(*) FROM cache_entry WHERE namespace = ? AND expires_at > ?")) {
                count.setString(1, namespace);
                count.setLong(2, clock.instant().toEpochMilli());
                try (ResultSet rs = count.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            }
        });
    }
}
