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
                    """),
            new SqliteMigration(4, """
                    CREATE TABLE request_log (
                        sequence         INTEGER PRIMARY KEY AUTOINCREMENT,
                        id               TEXT NOT NULL,
                        api_key_id       TEXT,
                        trace_id         TEXT,
                        route_alias      TEXT,
                        provider         TEXT,
                        model            TEXT,
                        prompt_id        TEXT,
                        prompt_version   INTEGER,
                        streamed         INTEGER NOT NULL,
                        cache_outcome    TEXT,
                        similarity       REAL,
                        input_tokens     INTEGER,
                        output_tokens    INTEGER,
                        cost_usd         TEXT,
                        saved_usd        TEXT,
                        ttfb_ms          INTEGER,
                        total_ms         INTEGER,
                        attempt_count    INTEGER,
                        failover_chain   TEXT NOT NULL,
                        status           TEXT,
                        error_code       TEXT,
                        created_at       TEXT NOT NULL,
                        created_at_nanos INTEGER NOT NULL
                    );
                    CREATE INDEX request_log_created_at ON request_log (created_at_nanos);
                    """),
            new SqliteMigration(5, """
                    CREATE TABLE cache_entry (
                        namespace      TEXT NOT NULL,
                        exact_hash     TEXT NOT NULL,
                        model          TEXT NOT NULL,
                        response_body  TEXT NOT NULL,
                        bytes          INTEGER NOT NULL,
                        expires_at     INTEGER NOT NULL,
                        last_used      INTEGER NOT NULL,
                        PRIMARY KEY (namespace, exact_hash)
                    );
                    CREATE INDEX cache_entry_last_used ON cache_entry (last_used);
                    """),
            new SqliteMigration(6, """
                    ALTER TABLE request_log ADD COLUMN session_id TEXT;
                    ALTER TABLE request_log ADD COLUMN tool_calls TEXT NOT NULL DEFAULT '';
                    CREATE INDEX request_log_session ON request_log (api_key_id, session_id);
                    """),
            new SqliteMigration(7, """
                    ALTER TABLE api_key ADD COLUMN pii_mode TEXT NOT NULL DEFAULT 'off';
                    ALTER TABLE api_key ADD COLUMN pii_categories TEXT NOT NULL
                        DEFAULT 'CREDIT_CARD,EMAIL,IBAN,IP_ADDRESS,PHONE,SECRET,SSN';
                    """),
            new SqliteMigration(8, """
                    CREATE TABLE budget_alert_fired (
                        month    TEXT NOT NULL,
                        key_id   TEXT NOT NULL,
                        alert_id TEXT NOT NULL,
                        PRIMARY KEY (month, key_id, alert_id)
                    );
                    """),
            new SqliteMigration(9, """
                    ALTER TABLE api_key ADD COLUMN max_reasoning_budget_tokens INTEGER;
                    """),
            new SqliteMigration(10, """
                    CREATE TABLE mcp_server (
                        name           TEXT PRIMARY KEY,
                        url            TEXT NOT NULL,
                        credential_env TEXT,
                        created_at     TEXT NOT NULL
                    );
                    CREATE TABLE api_key_mcp_access (
                        api_key_id  TEXT NOT NULL REFERENCES api_key (id) ON DELETE CASCADE,
                        server_name TEXT NOT NULL,
                        tools       TEXT NOT NULL,
                        PRIMARY KEY (api_key_id, server_name)
                    );
                    CREATE TABLE mcp_tool_call (
                        sequence         INTEGER PRIMARY KEY AUTOINCREMENT,
                        id               TEXT NOT NULL,
                        api_key_id       TEXT,
                        server_name      TEXT NOT NULL,
                        tool_name        TEXT NOT NULL,
                        arguments_sha256 TEXT NOT NULL,
                        duration_ms      INTEGER NOT NULL,
                        outcome          TEXT NOT NULL,
                        session_id       TEXT,
                        created_at       TEXT NOT NULL
                    );
                    """),
            new SqliteMigration(11, """
                    ALTER TABLE request_log ADD COLUMN tier TEXT;
                    ALTER TABLE request_log ADD COLUMN tier_classified TEXT;
                    """),
            new SqliteMigration(12, """
                    CREATE TABLE batch_file (
                        id               TEXT PRIMARY KEY,
                        api_key_id       TEXT NOT NULL,
                        provider         TEXT NOT NULL,
                        provider_file_id TEXT NOT NULL,
                        purpose          TEXT NOT NULL,
                        route_alias      TEXT NOT NULL,
                        model            TEXT NOT NULL,
                        usage_claimed    INTEGER NOT NULL DEFAULT 0,
                        created_at       TEXT NOT NULL
                    );
                    CREATE TABLE batch_job (
                        id                TEXT PRIMARY KEY,
                        api_key_id        TEXT NOT NULL,
                        provider          TEXT NOT NULL,
                        provider_batch_id TEXT NOT NULL,
                        route_alias       TEXT NOT NULL,
                        model             TEXT NOT NULL,
                        endpoint          TEXT NOT NULL,
                        input_file_id     TEXT NOT NULL,
                        output_file_id    TEXT,
                        status            TEXT NOT NULL,
                        total_count       INTEGER NOT NULL,
                        completed_count   INTEGER NOT NULL,
                        failed_count      INTEGER NOT NULL,
                        created_at        TEXT NOT NULL
                    );
                    CREATE INDEX batch_job_key_created ON batch_job (api_key_id, created_at);
                    """),
            new SqliteMigration(13, """
                    ALTER TABLE request_log ADD COLUMN ab_arm TEXT;
                    """),
            new SqliteMigration(14, """
                    CREATE TABLE prompt_eval_suite (
                        prompt_name   TEXT PRIMARY KEY,
                        cases         TEXT NOT NULL,
                        gate_required INTEGER NOT NULL DEFAULT 0
                    );
                    CREATE TABLE prompt_eval_run (
                        sequence    INTEGER PRIMARY KEY AUTOINCREMENT,
                        id          TEXT NOT NULL UNIQUE,
                        prompt_name TEXT NOT NULL,
                        version     INTEGER NOT NULL,
                        model       TEXT NOT NULL,
                        min_score   REAL NOT NULL,
                        results     TEXT NOT NULL,
                        created_at  TEXT NOT NULL
                    );
                    CREATE INDEX prompt_eval_run_version ON prompt_eval_run (prompt_name, version, sequence);
                    """),
            new SqliteMigration(15, """
                    ALTER TABLE request_log ADD COLUMN customer_id TEXT;
                    ALTER TABLE request_log ADD COLUMN feature_id TEXT;
                    CREATE INDEX request_log_key_customer_created ON request_log (api_key_id, customer_id, created_at);
                    """),
            new SqliteMigration(16, """
                    CREATE TABLE provider_credential (
                        name        TEXT PRIMARY KEY,
                        key_id      TEXT NOT NULL,
                        nonce       TEXT NOT NULL,
                        ciphertext  TEXT NOT NULL,
                        created_at  TEXT NOT NULL,
                        updated_at  TEXT NOT NULL
                    );
                    """),
            new SqliteMigration(17, """
                    CREATE TABLE api_key_ip_allowlist (
                        api_key_id TEXT NOT NULL REFERENCES api_key (id) ON DELETE CASCADE,
                        position   INTEGER NOT NULL,
                        entry      TEXT NOT NULL,
                        PRIMARY KEY (api_key_id, position)
                    );
                    """),
            new SqliteMigration(18, """
                    CREATE TABLE api_key_customer_budget (
                        api_key_id  TEXT NOT NULL REFERENCES api_key (id) ON DELETE CASCADE,
                        customer_id TEXT NOT NULL,
                        monthly_usd TEXT NOT NULL,
                        PRIMARY KEY (api_key_id, customer_id)
                    );
                    ALTER TABLE batch_job ADD COLUMN customer_id TEXT;
                    ALTER TABLE batch_job ADD COLUMN feature_id TEXT;
                    """),
            new SqliteMigration(19, """
                    ALTER TABLE request_log ADD COLUMN tier_savings_usd TEXT;
                    """),
            new SqliteMigration(20, """
                    CREATE TABLE api_key_provider_credential (
                        api_key_id      TEXT NOT NULL REFERENCES api_key (id) ON DELETE CASCADE,
                        provider        TEXT NOT NULL,
                        credential_name TEXT NOT NULL,
                        PRIMARY KEY (api_key_id, provider)
                    );
                    """),
            new SqliteMigration(21, """
                    CREATE TABLE api_key_spend_anomaly (
                        api_key_id     TEXT PRIMARY KEY REFERENCES api_key (id) ON DELETE CASCADE,
                        anomaly_action TEXT NOT NULL,
                        multiplier     TEXT NOT NULL,
                        min_spend_usd  TEXT NOT NULL,
                        paused_at      TEXT,
                        resumed_at     TEXT,
                        alert_count    INTEGER NOT NULL,
                        last_alert_at  TEXT
                    );
                    """),
            new SqliteMigration(22, """
                    ALTER TABLE request_log ADD COLUMN tool_result_flags TEXT NOT NULL DEFAULT '';
                    """),
            new SqliteMigration(23, """
                    ALTER TABLE batch_file ADD COLUMN input_content BLOB;
                    ALTER TABLE batch_file ADD COLUMN estimated_tokens INTEGER NOT NULL DEFAULT 0;
                    ALTER TABLE batch_job ADD COLUMN error_file_id TEXT;
                    ALTER TABLE batch_job ADD COLUMN reserved_tokens INTEGER NOT NULL DEFAULT 0;
                    ALTER TABLE batch_job ADD COLUMN settled INTEGER NOT NULL DEFAULT 0;
                    ALTER TABLE batch_job ADD COLUMN input_tokens INTEGER;
                    ALTER TABLE batch_job ADD COLUMN output_tokens INTEGER;
                    ALTER TABLE batch_job ADD COLUMN cost_usd TEXT;
                    CREATE INDEX batch_job_unsettled ON batch_job (settled, created_at);
                    """),
            new SqliteMigration(24, """
                    ALTER TABLE api_key ADD COLUMN mcp_tool_calls_per_minute INTEGER;
                    """),
            new SqliteMigration(25, """
                    CREATE TABLE shadow_record (
                        sequence           INTEGER PRIMARY KEY AUTOINCREMENT,
                        id                 TEXT NOT NULL UNIQUE,
                        route_alias        TEXT NOT NULL,
                        candidate_route    TEXT NOT NULL,
                        api_key_id         TEXT,
                        status             TEXT NOT NULL,
                        error_code         TEXT,
                        primary_latency_ms INTEGER NOT NULL,
                        latency_ms         INTEGER NOT NULL,
                        input_tokens       INTEGER NOT NULL,
                        output_tokens      INTEGER NOT NULL,
                        cost_usd           TEXT NOT NULL,
                        primary_output     TEXT,
                        output             TEXT,
                        judge_score        INTEGER,
                        judge_cost_usd     TEXT NOT NULL,
                        created_at         TEXT NOT NULL,
                        created_at_millis  INTEGER NOT NULL
                    );
                    CREATE INDEX shadow_record_route_created ON shadow_record (route_alias, created_at_millis);
                    """),
            new SqliteMigration(28, """
                    ALTER TABLE request_log ADD COLUMN linked_request_id TEXT;
                    """));

    private LiteSchema() {
    }

    public static SqliteDatabase open(Path dataDir) {
        return SqliteDatabase.open(dataDir, MIGRATIONS);
    }
}
