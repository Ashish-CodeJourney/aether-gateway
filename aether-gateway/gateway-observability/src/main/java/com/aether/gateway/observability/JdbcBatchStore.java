package com.aether.gateway.observability;

import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchFilePurpose;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.port.BatchStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

public class JdbcBatchStore implements BatchStorePort {

    private static final String JOB_COLUMNS = """
            id, api_key_id, provider, provider_batch_id, route_alias, model, endpoint, input_file_id, output_file_id,
            status, total_count, completed_count, failed_count, created_at, customer_id, feature_id, error_file_id, reserved_tokens""";

    private final JdbcClient jdbcClient;

    public JdbcBatchStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void saveFile(BatchFile file) {
        jdbcClient.sql("""
                        INSERT INTO batch_file (id, api_key_id, provider, provider_file_id, purpose, route_alias, model, created_at,
                            estimated_tokens)
                        VALUES (:id, :apiKeyId, :provider, :providerFileId, :purpose, :routeAlias, :model, :createdAt,
                            :estimatedTokens)
                        ON CONFLICT (id) DO NOTHING
                        """)
                .param("id", file.id())
                .param("apiKeyId", file.apiKeyId())
                .param("provider", file.provider())
                .param("providerFileId", file.providerFileId())
                .param("purpose", file.purpose().name())
                .param("routeAlias", file.routeAlias())
                .param("model", file.model())
                .param("createdAt", Timestamp.from(file.createdAt()))
                .param("estimatedTokens", file.estimatedTokens())
                .update();
    }

    @Override
    public Optional<BatchFile> findFile(String id) {
        return jdbcClient.sql("""
                        SELECT id, api_key_id, provider, provider_file_id, purpose, route_alias, model, created_at, estimated_tokens
                        FROM batch_file WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, rowNum) -> new BatchFile(rs.getString("id"), rs.getString("api_key_id"), rs.getString("provider"),
                        rs.getString("provider_file_id"), BatchFilePurpose.valueOf(rs.getString("purpose")),
                        rs.getString("route_alias"), rs.getString("model"), rs.getTimestamp("created_at").toInstant(),
                        rs.getLong("estimated_tokens")))
                .optional();
    }

    @Override
    public void saveJob(BatchJob job) {
        jdbcClient.sql("INSERT INTO batch_job (" + JOB_COLUMNS + """
                        ) VALUES (:id, :apiKeyId, :provider, :providerBatchId, :routeAlias, :model, :endpoint, :inputFileId,
                                  :outputFileId, :status, :total, :completed, :failed, :createdAt, :customerId, :featureId,
                                  :errorFileId, :reservedTokens)
                        ON CONFLICT (id) DO UPDATE SET output_file_id = EXCLUDED.output_file_id, status = EXCLUDED.status,
                            total_count = EXCLUDED.total_count, completed_count = EXCLUDED.completed_count,
                            failed_count = EXCLUDED.failed_count, customer_id = EXCLUDED.customer_id,
                            feature_id = EXCLUDED.feature_id, error_file_id = EXCLUDED.error_file_id,
                            reserved_tokens = EXCLUDED.reserved_tokens, updated_at = now()
                        """)
                .param("id", job.id())
                .param("apiKeyId", job.apiKeyId())
                .param("provider", job.provider())
                .param("providerBatchId", job.providerBatchId())
                .param("routeAlias", job.routeAlias())
                .param("model", job.model())
                .param("endpoint", job.endpoint())
                .param("inputFileId", job.inputFileId())
                .param("outputFileId", job.outputFileId())
                .param("status", job.status())
                .param("total", job.counts().total())
                .param("completed", job.counts().completed())
                .param("failed", job.counts().failed())
                .param("createdAt", Timestamp.from(job.createdAt()))
                .param("customerId", job.attribution().customerId())
                .param("featureId", job.attribution().featureId())
                .param("errorFileId", job.errorFileId())
                .param("reservedTokens", job.reservedTokens())
                .update();
    }

    @Override
    public Optional<BatchJob> findJob(String id) {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS + " FROM batch_job WHERE id = :id")
                .param("id", id)
                .query(JdbcBatchStore::toJob)
                .optional();
    }

    @Override
    public List<BatchJob> jobsForKey(String apiKeyId, int limit) {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS
                        + " FROM batch_job WHERE api_key_id = :apiKeyId ORDER BY created_at DESC LIMIT :limit")
                .param("apiKeyId", apiKeyId)
                .param("limit", Math.max(0, limit))
                .query(JdbcBatchStore::toJob)
                .list();
    }

    @Override
    public boolean claimUsage(String fileId) {
        return jdbcClient.sql("UPDATE batch_file SET usage_claimed = TRUE WHERE id = :id AND NOT usage_claimed")
                .param("id", fileId)
                .update() == 1;
    }

    private static BatchJob toJob(ResultSet rs, int rowNum) throws SQLException {
        return new BatchJob(rs.getString("id"), rs.getString("api_key_id"), rs.getString("provider"),
                rs.getString("provider_batch_id"), rs.getString("route_alias"), rs.getString("model"), rs.getString("endpoint"),
                rs.getString("input_file_id"), rs.getString("output_file_id"), rs.getString("status"),
                new BatchCounts(rs.getInt("total_count"), rs.getInt("completed_count"), rs.getInt("failed_count")),
                rs.getTimestamp("created_at").toInstant(),
                new RequestAttribution(rs.getString("customer_id"), rs.getString("feature_id")),
                rs.getString("error_file_id"), rs.getLong("reserved_tokens"));
    }

    @Override
    public void saveInputContent(String fileId, byte[] jsonl) {
        jdbcClient.sql("UPDATE batch_file SET input_content = :content WHERE id = :id")
                .param("content", jsonl)
                .param("id", fileId)
                .update();
    }

    @Override
    public Optional<byte[]> inputContent(String fileId) {
        return jdbcClient.sql("SELECT input_content FROM batch_file WHERE id = :id AND input_content IS NOT NULL")
                .param("id", fileId)
                .query((rs, rowNum) -> rs.getBytes(1))
                .optional();
    }

    @Override
    public boolean claimSettlement(String jobId) {
        return jdbcClient.sql("UPDATE batch_job SET settled = TRUE WHERE id = :id AND NOT settled")
                .param("id", jobId)
                .update() == 1;
    }

    @Override
    public List<BatchJob> unsettledJobs(int limit) {
        return jdbcClient.sql("SELECT " + JOB_COLUMNS + " FROM batch_job WHERE NOT settled ORDER BY created_at ASC LIMIT :limit")
                .param("limit", Math.max(0, limit))
                .query(JdbcBatchStore::toJob)
                .list();
    }

    @Override
    public void recordUsage(String jobId, com.aether.gateway.core.domain.batch.BatchUsage usage) {
        jdbcClient.sql("UPDATE batch_job SET input_tokens = :input, output_tokens = :output, cost_usd = :cost WHERE id = :id")
                .param("input", usage.inputTokens())
                .param("output", usage.outputTokens())
                .param("cost", usage.costUsd())
                .param("id", jobId)
                .update();
    }

    @Override
    public Optional<com.aether.gateway.core.domain.batch.BatchUsage> usage(String jobId) {
        return jdbcClient.sql("SELECT input_tokens, output_tokens, cost_usd FROM batch_job WHERE id = :id AND input_tokens IS NOT NULL")
                .param("id", jobId)
                .query((rs, rowNum) -> new com.aether.gateway.core.domain.batch.BatchUsage(
                        rs.getLong("input_tokens"), rs.getLong("output_tokens"), rs.getBigDecimal("cost_usd")))
                .optional();
    }
}
