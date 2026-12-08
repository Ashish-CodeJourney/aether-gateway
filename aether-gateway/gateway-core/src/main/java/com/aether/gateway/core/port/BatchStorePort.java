package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchJob;

import java.util.List;
import java.util.Optional;

/** Issue #26: driven port for batch jobs and their files, so ownership and billing survive across requests. */
public interface BatchStorePort {

    void saveFile(BatchFile file);

    Optional<BatchFile> findFile(String id);

    /** Inserts the job, or replaces the stored job with the same id. */
    void saveJob(BatchJob job);

    Optional<BatchJob> findJob(String id);

    /** The key's jobs, newest first. */
    List<BatchJob> jobsForKey(String apiKeyId, int limit);

    /**
     * Marks a file's usage as billed. True only for the first call per
     * file, so downloading results twice never charges twice.
     */
    boolean claimUsage(String fileId);
}
