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

    /** Keeps a batch input file's content in the gateway, for providers with no file API of their own. */
    void saveInputContent(String fileId, byte[] jsonl);

    Optional<byte[]> inputContent(String fileId);

    /**
     * Marks a job's usage as settled against the key's budget. True only
     * for the first call per job, so a batch is never billed twice
     * whether the poller, a retrieve or a download gets there first.
     */
    boolean claimSettlement(String jobId);

    /** Jobs not yet settled, oldest first, for the background poller. */
    List<BatchJob> unsettledJobs(int limit);

    /** Records a settled batch's real usage and cost. */
    void recordUsage(String jobId, com.aether.gateway.core.domain.batch.BatchUsage usage);

    Optional<com.aether.gateway.core.domain.batch.BatchUsage> usage(String jobId);
}
