package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptNotFoundException;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.sqlite.SqliteDatabase;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class SqlitePromptRegistry implements PromptRegistryPort {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String VERSION_COLUMNS = """
            SELECT p.id, p.name, v.version, v.template, v.variables, v.model_defaults, v.created_at
            FROM prompt p JOIN prompt_version v ON v.prompt_id = p.id
            """;

    private final SqliteDatabase database;
    private final InstantSource clock;

    public SqlitePromptRegistry(SqliteDatabase database, InstantSource clock) {
        this.database = database;
        this.clock = clock;
    }

    @Override
    public String createPrompt(String promptName) {
        String id = UUID.randomUUID().toString();
        return database.write(c -> {
            if (promptIdFor(c, promptName).isPresent()) {
                throw new IllegalArgumentException("A prompt named '" + promptName + "' already exists");
            }
            try (PreparedStatement insert = c.prepareStatement("INSERT INTO prompt (id, name) VALUES (?, ?)")) {
                insert.setString(1, id);
                insert.setString(2, promptName);
                insert.executeUpdate();
            }
            return id;
        });
    }

    @Override
    public PromptVersion createVersion(String promptName, List<ChatMessage> template, Set<String> variables, String modelDefaultsJson) {
        return database.write(c -> {
            String promptId = promptIdFor(c, promptName).orElseThrow(() -> new PromptNotFoundException(promptName));
            var version = new PromptVersion(promptId, promptName, nextVersion(c, promptId),
                    List.copyOf(template), Set.copyOf(variables), modelDefaultsJson, clock.instant());
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO prompt_version (prompt_id, version, template, variables, model_defaults, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, promptId);
                insert.setInt(2, version.version());
                insert.setString(3, JSON.writeValueAsString(version.template()));
                insert.setString(4, JSON.writeValueAsString(version.variables()));
                insert.setString(5, modelDefaultsJson);
                insert.setString(6, version.createdAt().toString());
                insert.executeUpdate();
            }
            return version;
        });
    }

    @Override
    public void setAlias(String promptName, String alias, int version) {
        database.write(c -> {
            String promptId = promptIdFor(c, promptName).orElseThrow(() -> new PromptNotFoundException(promptName));
            try (PreparedStatement upsert = c.prepareStatement("""
                    INSERT INTO prompt_alias (prompt_id, alias, version) VALUES (?, ?, ?)
                    ON CONFLICT (prompt_id, alias) DO UPDATE SET version = excluded.version
                    """)) {
                upsert.setString(1, promptId);
                upsert.setString(2, alias);
                upsert.setInt(3, version);
                upsert.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public Optional<PromptVersion> findByNameAndVersion(String promptName, int version) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(VERSION_COLUMNS + " WHERE p.name = ? AND v.version = ?")) {
                select.setString(1, promptName);
                select.setInt(2, version);
                return single(select);
            }
        });
    }

    @Override
    public Optional<PromptVersion> findByNameAndAlias(String promptName, String alias) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(VERSION_COLUMNS
                    + " JOIN prompt_alias a ON a.prompt_id = p.id AND a.version = v.version WHERE p.name = ? AND a.alias = ?")) {
                select.setString(1, promptName);
                select.setString(2, alias);
                return single(select);
            }
        });
    }

    private static Optional<String> promptIdFor(Connection c, String promptName) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT id FROM prompt WHERE name = ?")) {
            select.setString(1, promptName);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        }
    }

    private static int nextVersion(Connection c, String promptId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT coalesce(max(version), 0) + 1 FROM prompt_version WHERE prompt_id = ?")) {
            select.setString(1, promptId);
            try (ResultSet rs = select.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static Optional<PromptVersion> single(PreparedStatement select) throws SQLException {
        try (ResultSet rs = select.executeQuery()) {
            return rs.next() ? Optional.of(versionOf(rs)) : Optional.empty();
        }
    }

    private static PromptVersion versionOf(ResultSet rs) throws SQLException {
        return new PromptVersion(
                rs.getString("id"),
                rs.getString("name"),
                rs.getInt("version"),
                List.copyOf(JSON.readValue(rs.getString("template"),
                        JSON.getTypeFactory().constructCollectionType(List.class, ChatMessage.class))),
                Set.copyOf(JSON.readValue(rs.getString("variables"),
                        JSON.getTypeFactory().constructCollectionType(Set.class, String.class))),
                rs.getString("model_defaults"),
                Instant.parse(rs.getString("created_at")));
    }
}
