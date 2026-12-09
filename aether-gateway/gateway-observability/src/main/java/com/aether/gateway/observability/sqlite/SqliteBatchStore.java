package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchFilePurpose;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.port.BatchStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SqliteBatchStore implements BatchStorePort {

    private static final String JOB_COLUMNS = """
            id, api_key_id, provider, provider_batch_id, route_alias, model, endpoint, input_file_id, output_file_id,
            status, total_count, completed_count, failed_count, created_at, customer_id, feature_id""";

    private final SqliteDatabase database;

    public SqliteBatchStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public void saveFile(BatchFile file) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT OR IGNORE INTO batch_file (id, api_key_id, provider, provider_file_id, purpose, route_alias, model, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, file.id());
                insert.setString(2, file.apiKeyId());
                insert.setString(3, file.provider());
                insert.setString(4, file.providerFileId());
                insert.setString(5, file.purpose().name());
                insert.setString(6, file.routeAlias());
                insert.setString(7, file.model());
                insert.setString(8, file.createdAt().toString());
                return insert.executeUpdate();
            }
        });
    }

    @Override
    public Optional<BatchFile> findFile(String id) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("""
                    SELECT id, api_key_id, provider, provider_file_id, purpose, route_alias, model, created_at
                    FROM batch_file WHERE id = ?
                    """)) {
                select.setString(1, id);
                try (ResultSet rs = select.executeQuery()) {
                    return rs.next()
                            ? Optional.of(new BatchFile(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            BatchFilePurpose.valueOf(rs.getString(5)), rs.getString(6), rs.getString(7), Instant.parse(rs.getString(8))))
                            : Optional.empty();
                }
            }
        });
    }

    @Override
    public void saveJob(BatchJob job) {
        database.write(c -> {
            try (PreparedStatement upsert = c.prepareStatement(
                    "INSERT OR REPLACE INTO batch_job (" + JOB_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                upsert.setString(1, job.id());
                upsert.setString(2, job.apiKeyId());
                upsert.setString(3, job.provider());
                upsert.setString(4, job.providerBatchId());
                upsert.setString(5, job.routeAlias());
                upsert.setString(6, job.model());
                upsert.setString(7, job.endpoint());
                upsert.setString(8, job.inputFileId());
                upsert.setString(9, job.outputFileId());
                upsert.setString(10, job.status());
                upsert.setInt(11, job.counts().total());
                upsert.setInt(12, job.counts().completed());
                upsert.setInt(13, job.counts().failed());
                upsert.setString(14, job.createdAt().toString());
                upsert.setString(15, job.attribution().customerId());
                upsert.setString(16, job.attribution().featureId());
                return upsert.executeUpdate();
            }
        });
    }

    @Override
    public Optional<BatchJob> findJob(String id) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + JOB_COLUMNS + " FROM batch_job WHERE id = ?")) {
                select.setString(1, id);
                try (ResultSet rs = select.executeQuery()) {
                    return rs.next() ? Optional.of(toJob(rs)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public List<BatchJob> jobsForKey(String apiKeyId, int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + JOB_COLUMNS
                    + " FROM batch_job WHERE api_key_id = ? ORDER BY created_at DESC LIMIT ?")) {
                select.setString(1, apiKeyId);
                select.setInt(2, Math.max(0, limit));
                List<BatchJob> rows = new ArrayList<>();
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        rows.add(toJob(rs));
                    }
                }
                return List.copyOf(rows);
            }
        });
    }

    @Override
    public boolean claimUsage(String fileId) {
        return database.write(c -> {
            try (PreparedStatement update = c.prepareStatement(
                    "UPDATE batch_file SET usage_claimed = 1 WHERE id = ? AND usage_claimed = 0")) {
                update.setString(1, fileId);
                return update.executeUpdate() == 1;
            }
        });
    }

    private static BatchJob toJob(ResultSet rs) throws SQLException {
        return new BatchJob(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                new BatchCounts(rs.getInt(11), rs.getInt(12), rs.getInt(13)), Instant.parse(rs.getString(14)),
                new RequestAttribution(rs.getString(15), rs.getString(16)));
    }
}
