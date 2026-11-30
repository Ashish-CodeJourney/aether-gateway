package com.aether.gateway.sqlite;

import java.nio.file.Path;
import java.util.List;

public final class LiteSchema {

    public static final List<SqliteMigration> MIGRATIONS = List.of(
            new SqliteMigration(1, """
                    CREATE TABLE api_key (
                        id                   TEXT PRIMARY KEY,
                        name                 TEXT NOT NULL,
                        key_prefix           TEXT NOT NULL,
                        key_hash             TEXT NOT NULL UNIQUE,
                        rps_limit            INTEGER,
                        concurrency_limit    INTEGER,
                        monthly_token_budget INTEGER,
                        enabled              INTEGER NOT NULL,
                        created_at           TEXT NOT NULL,
                        sequence             INTEGER NOT NULL
                    );
                    CREATE TABLE api_key_tag (
                        api_key_id TEXT NOT NULL REFERENCES api_key (id) ON DELETE CASCADE,
                        position   INTEGER NOT NULL,
                        tag        TEXT NOT NULL,
                        PRIMARY KEY (api_key_id, position)
                    );
                    """),
            new SqliteMigration(2, """
                    CREATE TABLE quota_usage (
                        key_id TEXT NOT NULL,
                        month  TEXT NOT NULL,
                        used   INTEGER NOT NULL,
                        PRIMARY KEY (key_id, month)
                    );
                    CREATE TABLE quota_reservation (
                        key_id     TEXT NOT NULL,
                        request_id TEXT NOT NULL,
                        tokens     INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL,
                        PRIMARY KEY (key_id, request_id)
                    );
                    """),
            new SqliteMigration(3, """
                    CREATE TABLE prompt (
                        id   TEXT PRIMARY KEY,
                        name TEXT NOT NULL UNIQUE
                    );
                    CREATE TABLE prompt_version (
                        prompt_id      TEXT NOT NULL REFERENCES prompt (id),
                        version        INTEGER NOT NULL,
                        template       TEXT NOT NULL,
                        variables      TEXT NOT NULL,
                        model_defaults TEXT,
                        created_at     TEXT NOT NULL,
                        PRIMARY KEY (prompt_id, version)
                    );
                    CREATE TABLE prompt_alias (
                        prompt_id TEXT NOT NULL REFERENCES prompt (id),
                        alias     TEXT NOT NULL,
                        version   INTEGER NOT NULL,
                        PRIMARY KEY (prompt_id, alias)
                    );
                    """));

    private LiteSchema() {
    }

    public static SqliteDatabase open(Path dataDir) {
        return SqliteDatabase.open(dataDir, MIGRATIONS);
    }
}
