package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.domain.batch.BatchUsage;
import com.aether.gateway.core.port.BatchStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

class BatchAdminControllerTest {

    private static final String KEY = "6a2f4c1e-0000-4000-8000-000000000026";
    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    private static BatchJob job(String id, String status, Instant createdAt) {
        return new BatchJob(id, KEY, "anthropic", "msgbatch_" + id, "claude", "claude-haiku", "/v1/chat/completions",
                "file-in", null, status, new BatchCounts(10, 8, 2), createdAt).withReservedTokens(5000);
    }

    private static final class Store implements BatchStorePort {
        private final List<BatchJob> jobs;
        private final Map<String, BatchUsage> usage = new ConcurrentHashMap<>();

        Store(List<BatchJob> jobs) {
            this.jobs = jobs;
        }

        public void saveFile(BatchFile file) {
        }

        public Optional<BatchFile> findFile(String id) {
            return Optional.empty();
        }

        public void saveJob(BatchJob job) {
        }

        public Optional<BatchJob> findJob(String id) {
            return jobs.stream().filter(job -> job.id().equals(id)).findFirst();
        }

        public List<BatchJob> jobsForKey(String apiKeyId, int limit) {
            return jobs.stream().filter(job -> job.apiKeyId().equals(apiKeyId)).limit(limit).toList();
        }

        public boolean claimUsage(String fileId) {
            return false;
        }

        public void saveInputContent(String fileId, byte[] jsonl) {
        }

        public Optional<byte[]> inputContent(String fileId) {
            return Optional.empty();
        }

        public boolean claimSettlement(String jobId) {
            return false;
        }

        public List<BatchJob> unsettledJobs(int limit) {
            return List.of();
        }

        public void recordUsage(String jobId, BatchUsage batchUsage) {
            usage.put(jobId, batchUsage);
        }

        public Optional<BatchUsage> usage(String jobId) {
            return Optional.ofNullable(usage.get(jobId));
        }
    }

    @Test
    void anOperatorListsAKeysBatchesWithStatusCountsAndCost() {
        var store = new Store(List.of(job("batch_new", "in_progress", T0.plusSeconds(60)), job("batch_old", "completed", T0)));
        store.recordUsage("batch_old", new BatchUsage(1200, 300, new BigDecimal("0.0123")));
        var client = WebTestClient.bindToController(new BatchAdminController(store, Schedulers.immediate())).build();

        client.get().uri("/admin/api-keys/{id}/batches", KEY).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].id").isEqualTo("batch_new")
                .jsonPath("$[0].costUsd").doesNotExist()
                .jsonPath("$[1].status").isEqualTo("completed")
                .jsonPath("$[1].provider").isEqualTo("anthropic")
                .jsonPath("$[1].route").isEqualTo("claude")
                .jsonPath("$[1].total").isEqualTo(10)
                .jsonPath("$[1].completed").isEqualTo(8)
                .jsonPath("$[1].failed").isEqualTo(2)
                .jsonPath("$[1].reservedTokens").isEqualTo(5000)
                .jsonPath("$[1].inputTokens").isEqualTo(1200)
                .jsonPath("$[1].outputTokens").isEqualTo(300)
                .jsonPath("$[1].costUsd").isEqualTo(0.0123);
    }

    @Test
    void aMalformedKeyIdIsABadRequest() {
        var client = WebTestClient.bindToController(new BatchAdminController(new Store(List.of()), Schedulers.immediate())).build();

        client.get().uri("/admin/api-keys/not-a-uuid/batches").exchange().expectStatus().isBadRequest();
    }
}
