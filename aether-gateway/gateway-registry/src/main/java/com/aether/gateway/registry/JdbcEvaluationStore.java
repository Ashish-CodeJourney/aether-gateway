package com.aether.gateway.registry;

import com.aether.gateway.core.domain.eval.EvalRun;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.port.EvaluationStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/** Issue #30: JdbcClient against db/migrations/V18__prompt_evaluation.sql. */
public class JdbcEvaluationStore implements EvaluationStorePort {

    private static final String SELECT_RUN =
            "SELECT id, prompt_name, version, model, min_score, results::text AS results, created_at FROM prompt_eval_run";

    private final JdbcClient jdbcClient;

    public JdbcEvaluationStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void saveSuite(EvaluationSuite suite) {
        jdbcClient.sql("""
                        INSERT INTO prompt_eval_suite (prompt_name, cases, gate_required, updated_at)
                        VALUES (:promptName, :cases::jsonb, :gate, now())
                        ON CONFLICT (prompt_name) DO UPDATE
                            SET cases = excluded.cases, gate_required = excluded.gate_required, updated_at = now()
                        """)
                .param("promptName", suite.promptName())
                .param("cases", EvaluationJson.casesToJson(suite.cases()))
                .param("gate", suite.gateRequired())
                .update();
    }

    @Override
    public Optional<EvaluationSuite> findSuite(String promptName) {
        return jdbcClient.sql("SELECT cases::text AS cases, gate_required FROM prompt_eval_suite WHERE prompt_name = :promptName")
                .param("promptName", promptName)
                .query((rs, rowNum) -> new EvaluationSuite(
                        promptName, EvaluationJson.casesFromJson(rs.getString("cases")), rs.getBoolean("gate_required")))
                .optional();
    }

    @Override
    public void saveRun(EvalRun run) {
        jdbcClient.sql("""
                        INSERT INTO prompt_eval_run (id, prompt_name, version, model, min_score, results, created_at)
                        VALUES (:id, :promptName, :version, :model, :minScore, :results::jsonb, :createdAt)
                        """)
                .param("id", run.id())
                .param("promptName", run.promptName())
                .param("version", run.version())
                .param("model", run.model())
                .param("minScore", run.minScore())
                .param("results", EvaluationJson.resultsToJson(run.results()))
                .param("createdAt", Timestamp.from(run.createdAt()))
                .update();
    }

    @Override
    public Optional<EvalRun> findRun(String id) {
        return jdbcClient.sql(SELECT_RUN + " WHERE id = :id").param("id", id).query(JdbcEvaluationStore::toRun).optional();
    }

    @Override
    public List<EvalRun> runs(String promptName, int version) {
        return jdbcClient.sql(SELECT_RUN + " WHERE prompt_name = :promptName AND version = :version ORDER BY sequence DESC")
                .param("promptName", promptName)
                .param("version", version)
                .query(JdbcEvaluationStore::toRun)
                .list();
    }

    private static EvalRun toRun(ResultSet rs, int rowNum) throws SQLException {
        return new EvalRun(rs.getString("id"), rs.getString("prompt_name"), rs.getInt("version"), rs.getString("model"),
                rs.getDouble("min_score"), EvaluationJson.resultsFromJson(rs.getString("results")),
                rs.getTimestamp("created_at").toInstant());
    }
}
