package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CreatedApiKey;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.McpAccessPort;
import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.port.PiiPolicyAdminPort;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.quota.ApiKeyGenerator;
import com.aether.gateway.quota.ApiKeyHasher;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class SqliteApiKeyStore implements ApiKeyLookupPort, ApiKeyAdminPort, PiiPolicyLookupPort, PiiPolicyAdminPort, McpAccessPort {

    private static final String COLUMNS =
            "id, name, key_prefix, rps_limit, concurrency_limit, monthly_token_budget, enabled, created_at, max_reasoning_budget_tokens";

    private record NewKey(String name, String rawKey, List<String> tags, Integer rpsLimit, Integer concurrencyLimit,
                          Long monthlyTokenBudget, Integer maxReasoningBudgetTokens) {
    }

    private final SqliteDatabase database;
    private final InstantSource clock;

    public SqliteApiKeyStore(SqliteDatabase database, InstantSource clock) {
        this.database = database;
        this.clock = clock;
    }

    @Override
    public CreatedApiKey create(String name, List<String> tags, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                                Integer maxReasoningBudgetTokens) {
        String rawKey = ApiKeyGenerator.generateRawKey();
        ApiKeySummary summary = database.write(c -> insert(c,
                new NewKey(name, rawKey, tags, rpsLimit, concurrencyLimit, monthlyTokenBudget, maxReasoningBudgetTokens)));
        return new CreatedApiKey(summary, rawKey);
    }

    @Override
    public PiiPolicy policyFor(String keyId) {
        return find(keyId).orElse(PiiPolicy.OFF);
    }

    @Override
    public Optional<PiiPolicy> find(String keyId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT pii_mode, pii_categories FROM api_key WHERE id = ?")) {
                select.setString(1, keyId);
                try (ResultSet rs = select.executeQuery()) {
                    return rs.next()
                            ? Optional.of(new PiiPolicy(PiiMode.parse(rs.getString(1)), parseCategories(rs.getString(2))))
                            : Optional.<PiiPolicy>empty();
                }
            }
        });
    }

    @Override
    public boolean update(String keyId, PiiPolicy policy) {
        return database.write(c -> {
            try (PreparedStatement update = c.prepareStatement("UPDATE api_key SET pii_mode = ?, pii_categories = ? WHERE id = ?")) {
                update.setString(1, policy.mode().wireName());
                update.setString(2, policy.categories().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
                update.setString(3, keyId);
                return update.executeUpdate() == 1;
            }
        });
    }

    @Override
    public Optional<McpAccessPolicy> mcpAccessFor(String keyId) {
        return database.read(c -> keyExists(c, keyId) ? Optional.of(readMcpAccess(c, keyId)) : Optional.<McpAccessPolicy>empty());
    }

    @Override
    public boolean updateMcpAccess(String keyId, McpAccessPolicy policy) {
        return database.write(c -> {
            if (!keyExists(c, keyId)) {
                return false;
            }
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM api_key_mcp_access WHERE api_key_id = ?")) {
                delete.setString(1, keyId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO api_key_mcp_access (api_key_id, server_name, tools) VALUES (?, ?, ?)")) {
                for (var grant : policy.toolsByServer().entrySet()) {
                    insert.setString(1, keyId);
                    insert.setString(2, grant.getKey());
                    insert.setString(3, grant.getValue().stream().sorted().collect(Collectors.joining(",")));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement limit = c.prepareStatement("UPDATE api_key SET mcp_tool_calls_per_minute = ? WHERE id = ?")) {
                if (policy.toolCallsPerMinute().isPresent()) {
                    limit.setInt(1, policy.toolCallsPerMinute().getAsInt());
                } else {
                    limit.setNull(1, java.sql.Types.INTEGER);
                }
                limit.setString(2, keyId);
                limit.executeUpdate();
            }
            return true;
        });
    }

    private static boolean keyExists(Connection c, String keyId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT 1 FROM api_key WHERE id = ?")) {
            select.setString(1, keyId);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static McpAccessPolicy readMcpAccess(Connection c, String keyId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT server_name, tools FROM api_key_mcp_access WHERE api_key_id = ?")) {
            select.setString(1, keyId);
            var grants = new java.util.HashMap<String, java.util.Set<String>>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    grants.put(rs.getString(1), Stream.of(rs.getString(2).split(","))
                            .filter(tool -> !tool.isEmpty())
                            .collect(Collectors.toUnmodifiableSet()));
                }
            }
            return new McpAccessPolicy(grants, readToolCallLimit(c, keyId));
        }
    }

    private static java.util.OptionalInt readToolCallLimit(Connection c, String keyId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT mcp_tool_calls_per_minute FROM api_key WHERE id = ?")) {
            select.setString(1, keyId);
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    return java.util.OptionalInt.empty();
                }
                int limit = rs.getInt(1);
                return rs.wasNull() ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(limit);
            }
        }
    }

    private static java.util.Set<PiiCategory> parseCategories(String joined) {
        return Stream.of(joined.split(","))
                .filter(name -> !name.isEmpty())
                .map(PiiCategory::parse)
                .collect(Collectors.toUnmodifiableSet());
    }

    public ApiKeySummary registerBootstrapKey(String name, String rawKey) {
        return database.write(c -> findSummaryByHash(c, ApiKeyHasher.hash(rawKey))
                .orElseGet(() -> unchecked(() -> insert(c, new NewKey(name, rawKey, List.of(), null, null, null, null)))));
    }

    private ApiKeySummary insert(Connection c, NewKey key) throws SQLException {
        var summary = new ApiKeySummary(
                UUID.randomUUID().toString(), key.name(), ApiKeyGenerator.prefixOf(key.rawKey()), List.copyOf(key.tags()),
                key.rpsLimit(), key.concurrencyLimit(), key.monthlyTokenBudget(), null, true, clock.instant(),
                key.maxReasoningBudgetTokens());
        try (PreparedStatement insert = c.prepareStatement("""
                INSERT INTO api_key (id, name, key_prefix, key_hash, rps_limit, concurrency_limit, monthly_token_budget,
                                     enabled, created_at, max_reasoning_budget_tokens, sequence)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, (SELECT coalesce(max(sequence), 0) + 1 FROM api_key))
                """)) {
            insert.setString(1, summary.id());
            insert.setString(2, summary.name());
            insert.setString(3, summary.keyPrefix());
            insert.setString(4, ApiKeyHasher.hash(key.rawKey()));
            setNullable(insert, 5, summary.rpsLimit());
            setNullable(insert, 6, summary.concurrencyLimit());
            setNullable(insert, 7, summary.monthlyTokenBudget());
            insert.setString(8, summary.createdAt().toString());
            setNullable(insert, 9, summary.maxReasoningBudgetTokens());
            insert.executeUpdate();
        }
        insertTags(c, summary.id(), summary.tags());
        return summary;
    }

    private static void insertTags(Connection c, String keyId, List<String> tags) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement("INSERT INTO api_key_tag (api_key_id, position, tag) VALUES (?, ?, ?)")) {
            for (int position = 0; position < tags.size(); position++) {
                insert.setString(1, keyId);
                insert.setInt(2, position);
                insert.setString(3, tags.get(position));
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    @Override
    public Optional<ApiKeyContext> findByRawKey(String rawKey) {
        return database.read(c -> findSummaryByHash(c, ApiKeyHasher.hash(rawKey)))
                .filter(ApiKeySummary::enabled)
                .map(s -> new ApiKeyContext(s.id(), s.rpsLimit(), s.concurrencyLimit(), s.monthlyTokenBudget(), s.maxReasoningBudgetTokens(), s.tags()));
    }

    @Override
    public List<ApiKeySummary> list() {
        return database.read(c -> query(c, "SELECT " + COLUMNS + " FROM api_key ORDER BY sequence DESC", null));
    }

    @Override
    public Optional<ApiKeySummary> update(String id, Boolean enabled, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                                          Integer maxReasoningBudgetTokens) {
        return database.write(c -> {
            try (PreparedStatement update = c.prepareStatement("""
                    UPDATE api_key SET
                        enabled = coalesce(?, enabled),
                        rps_limit = coalesce(?, rps_limit),
                        concurrency_limit = coalesce(?, concurrency_limit),
                        monthly_token_budget = coalesce(?, monthly_token_budget),
                        max_reasoning_budget_tokens = coalesce(?, max_reasoning_budget_tokens)
                    WHERE id = ?
                    """)) {
                setNullable(update, 1, enabled == null ? null : enabled ? 1 : 0);
                setNullable(update, 2, rpsLimit);
                setNullable(update, 3, concurrencyLimit);
                setNullable(update, 4, monthlyTokenBudget);
                setNullable(update, 5, maxReasoningBudgetTokens);
                update.setString(6, id);
                update.executeUpdate();
            }
            return query(c, "SELECT " + COLUMNS + " FROM api_key WHERE id = ?", id).stream().findFirst();
        });
    }

    @Override
    public boolean delete(String id) {
        return database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM api_key WHERE id = ?")) {
                delete.setString(1, id);
                return delete.executeUpdate() > 0;
            }
        });
    }

    private static Optional<ApiKeySummary> findSummaryByHash(Connection c, String hash) throws SQLException {
        return query(c, "SELECT " + COLUMNS + " FROM api_key WHERE key_hash = ?", hash).stream().findFirst();
    }

    private static List<ApiKeySummary> query(Connection c, String sql, String parameter) throws SQLException {
        try (PreparedStatement select = c.prepareStatement(sql)) {
            if (parameter != null) {
                select.setString(1, parameter);
            }
            List<ApiKeySummary> rows = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    rows.add(summaryOf(c, rs));
                }
            }
            return List.copyOf(rows);
        }
    }

    private static ApiKeySummary summaryOf(Connection c, ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        return new ApiKeySummary(
                id, rs.getString("name"), rs.getString("key_prefix"), tagsOf(c, id),
                nullableInt(rs, "rps_limit"), nullableInt(rs, "concurrency_limit"), nullableLong(rs, "monthly_token_budget"),
                null, rs.getInt("enabled") == 1, Instant.parse(rs.getString("created_at")),
                nullableInt(rs, "max_reasoning_budget_tokens"));
    }

    private static List<String> tagsOf(Connection c, String keyId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT tag FROM api_key_tag WHERE api_key_id = ? ORDER BY position")) {
            select.setString(1, keyId);
            List<String> tags = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    tags.add(rs.getString(1));
                }
            }
            return List.copyOf(tags);
        }
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static void setNullable(PreparedStatement statement, int index, Number value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setLong(index, value.longValue());
        }
    }

    private interface SqlSupplier<T> {
        T get() throws SQLException;
    }

    private static <T> T unchecked(SqlSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
