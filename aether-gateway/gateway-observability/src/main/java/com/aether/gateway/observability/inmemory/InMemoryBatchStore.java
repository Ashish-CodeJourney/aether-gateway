package com.aether.gateway.observability.inmemory;

import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.port.BatchStorePort;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryBatchStore implements BatchStorePort {

    private final Map<String, BatchFile> files = new ConcurrentHashMap<>();
    private final Map<String, BatchJob> jobs = new ConcurrentHashMap<>();
    private final Set<String> claimed = ConcurrentHashMap.newKeySet();
    private final Map<String, byte[]> contents = new ConcurrentHashMap<>();
    private final Set<String> settled = ConcurrentHashMap.newKeySet();
    private final Map<String, com.aether.gateway.core.domain.batch.BatchUsage> usages = new ConcurrentHashMap<>();

    @Override
    public void saveFile(BatchFile file) {
        files.putIfAbsent(file.id(), file);
    }

    @Override
    public Optional<BatchFile> findFile(String id) {
        return Optional.ofNullable(files.get(id));
    }

    @Override
    public void saveJob(BatchJob job) {
        jobs.put(job.id(), job);
    }

    @Override
    public Optional<BatchJob> findJob(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    @Override
    public List<BatchJob> jobsForKey(String apiKeyId, int limit) {
        return jobs.values().stream()
                .filter(job -> job.apiKeyId().equals(apiKeyId))
                .sorted(Comparator.comparing(BatchJob::createdAt).reversed())
                .limit(Math.max(0, limit))
                .toList();
    }

    @Override
    public boolean claimUsage(String fileId) {
        return claimed.add(fileId);
    }

    @Override
    public void saveInputContent(String fileId, byte[] jsonl) {
        contents.put(fileId, jsonl.clone());
    }

    @Override
    public Optional<byte[]> inputContent(String fileId) {
        return Optional.ofNullable(contents.get(fileId)).map(byte[]::clone);
    }

    @Override
    public boolean claimSettlement(String jobId) {
        return jobs.containsKey(jobId) && settled.add(jobId);
    }

    @Override
    public List<BatchJob> unsettledJobs(int limit) {
        return jobs.values().stream()
                .filter(job -> !settled.contains(job.id()))
                .sorted(Comparator.comparing(BatchJob::createdAt))
                .limit(Math.max(0, limit))
                .toList();
    }

    @Override
    public void recordUsage(String jobId, com.aether.gateway.core.domain.batch.BatchUsage usage) {
        usages.put(jobId, usage);
    }

    @Override
    public Optional<com.aether.gateway.core.domain.batch.BatchUsage> usage(String jobId) {
        return Optional.ofNullable(usages.get(jobId));
    }
}
