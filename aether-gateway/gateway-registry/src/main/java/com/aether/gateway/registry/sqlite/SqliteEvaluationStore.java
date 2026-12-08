package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.eval.EvalRun;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.port.EvaluationStorePort;
import com.aether.gateway.registry.EvaluationJson;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Issue #30: evaluation suites and runs in the lite data file (LiteSchema migration 15). */
public class SqliteEvaluationStore implements EvaluationStorePort {

    private static final String SELECT_RUN =
            "SELECT id, prompt_name, version, model, min_score, results, created_at FROM prompt_eval_run";

    private final SqliteDatabase database;

    public SqliteEvaluationStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public void saveSuite(EvaluationSuite suite) {
        database.write(c -> {
            try (PreparedStatement upsert = c.prepareStatement("""
                    INSERT INTO prompt_eval_suite (prompt_name, cases, gate_required) VALUES (?, ?, ?)
                    ON CONFLICT (prompt_name) DO UPDATE SET cases = excluded.cases, gate_required = excluded.gate_required
                    """)) {
                upsert.setString(1, suite.promptName());
                upsert.setString(2, EvaluationJson.casesToJson(suite.cases()));
                upsert.setInt(3, suite.gateRequired() ? 1 : 0);
                return upsert.executeUpdate();
            }
        });
    }

    @Override
    public Optional<EvaluationSuite> findSuite(String promptName) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT cases, gate_required FROM prompt_eval_suite WHERE prompt_name = ?")) {
                select.setString(1, promptName);
                try (ResultSet rs = select.executeQuery()) {
                    return rs.next()
                            ? Optional.of(new EvaluationSuite(promptName, EvaluationJson.casesFromJson(rs.getString(1)), rs.getInt(2) == 1))
                            : Optional.empty();
                }
            }
        });
    }

    @Override
    public void saveRun(EvalRun run) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO prompt_eval_run (id, prompt_name, version, model, min_score, results, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, run.id());
                insert.setString(2, run.promptName());
                insert.setInt(3, run.version());
                insert.setString(4, run.model());
                insert.setDouble(5, run.minScore());
                insert.setString(6, EvaluationJson.resultsToJson(run.results()));
                insert.setString(7, run.createdAt().toString());
                return insert.executeUpdate();
            }
        });
    }

    @Override
    public Optional<EvalRun> findRun(String id) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(SELECT_RUN + " WHERE id = ?")) {
                select.setString(1, id);
                return readRuns(select).stream().findFirst();
            }
        });
    }

    @Override
    public List<EvalRun> runs(String promptName, int version) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    SELECT_RUN + " WHERE prompt_name = ? AND version = ? ORDER BY sequence DESC")) {
                select.setString(1, promptName);
                select.setInt(2, version);
                return readRuns(select);
            }
        });
    }

    private static List<EvalRun> readRuns(PreparedStatement select) throws SQLException {
        List<EvalRun> rows = new ArrayList<>();
        try (ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                rows.add(new EvalRun(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getDouble(5),
                        EvaluationJson.resultsFromJson(rs.getString(6)), Instant.parse(rs.getString(7))));
            }
        }
        return List.copyOf(rows);
    }
}
