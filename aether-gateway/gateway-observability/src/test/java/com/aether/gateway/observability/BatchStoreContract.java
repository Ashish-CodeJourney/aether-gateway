package com.aether.gateway.observability;

import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchFile;
import com.aether.gateway.core.domain.batch.BatchFilePurpose;
import com.aether.gateway.core.domain.batch.BatchJob;
import com.aether.gateway.core.port.BatchStorePort;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class BatchStoreContract {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00.123456Z");
    private static final String KEY = UUID.randomUUID().toString();

    protected abstract BatchStorePort store();

    private static BatchFile file(String id, BatchFilePurpose purpose) {
        return new BatchFile(id, KEY, "openai", "file-upstream-" + id, purpose, "gpt", "gpt-4o-mini", T0);
    }

    private static BatchJob job(String id, String apiKeyId, Instant createdAt) {
        return new BatchJob(id, apiKeyId, "openai", "batch-upstream-" + id, "gpt", "gpt-4o-mini", "/v1/chat/completions",
                "file-in", null, "validating", BatchCounts.NONE, createdAt);
    }

    @Test
    void aSavedFileIsReadBackWhole() {
        BatchFile file = file("file-1", BatchFilePurpose.INPUT);

        store().saveFile(file);

        assertThat(store().findFile("file-1")).contains(file);
    }

    @Test
    void anUnknownFileOrJobIsEmpty() {
        assertThat(store().findFile("missing")).isEmpty();
        assertThat(store().findJob("missing")).isEmpty();
    }

    @Test
    void aSavedJobIsReadBackWhole() {
        BatchJob job = job("batch_1", KEY, T0);

        store().saveJob(job);

        assertThat(store().findJob("batch_1")).contains(job);
    }

    @Test
    void aJobKeepsTheCustomerAndFeatureItWasCreatedFor() {
        BatchJob job = job("batch_attr", KEY, T0)
                .withAttribution(new com.aether.gateway.core.domain.RequestAttribution("acme", "nightly-summaries"));
        store().saveJob(job);

        store().saveJob(job.withProgress("completed", new BatchCounts(1, 1, 0), "file-out"));

        assertThat(store().findJob("batch_attr")).get()
                .extracting(BatchJob::attribution)
                .isEqualTo(new com.aether.gateway.core.domain.RequestAttribution("acme", "nightly-summaries"));
    }

    @Test
    void savingAJobAgainRecordsItsProgress() {
        BatchJob job = job("batch_1", KEY, T0);
        store().saveJob(job);

        BatchJob done = job.withProgress("completed", new BatchCounts(3, 2, 1), "file-out");
        store().saveJob(done);

        assertThat(store().findJob("batch_1")).contains(done);
    }

    @Test
    void jobsForAKeyAreNewestFirstAndExcludeOtherKeys() {
        store().saveJob(job("batch_old", KEY, T0));
        store().saveJob(job("batch_new", KEY, T0.plusSeconds(5)));
        store().saveJob(job("batch_other", UUID.randomUUID().toString(), T0.plusSeconds(9)));

        assertThat(store().jobsForKey(KEY, 10)).extracting(BatchJob::id).containsExactly("batch_new", "batch_old");
        assertThat(store().jobsForKey(KEY, 1)).extracting(BatchJob::id).containsExactly("batch_new");
    }

    @Test
    void usageIsClaimedOnlyOncePerFile() {
        store().saveFile(file("file-out", BatchFilePurpose.OUTPUT));

        assertThat(store().claimUsage("file-out")).isTrue();
        assertThat(store().claimUsage("file-out")).isFalse();
    }

    @Test
    void aFileKeepsItsEstimatedTokens() {
        BatchFile file = new BatchFile("file-est", KEY, "anthropic", "", BatchFilePurpose.INPUT, "claude", "claude-haiku", T0, 1234);

        store().saveFile(file);

        assertThat(store().findFile("file-est")).contains(file);
    }

    @Test
    void inputContentKeptByTheGatewayIsReadBack() {
        store().saveFile(file("file-held", BatchFilePurpose.INPUT));

        store().saveInputContent("file-held", "{\"custom_id\":\"a\"}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertThat(store().inputContent("file-held")).get()
                .satisfies(bytes -> assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("{\"custom_id\":\"a\"}\n"));
        assertThat(store().inputContent("missing")).isEmpty();
    }

    @Test
    void aJobKeepsItsReservationAndErrorFile() {
        BatchJob job = job("batch_res", KEY, T0).withReservedTokens(5000);
        store().saveJob(job);

        BatchJob done = job.withProgress("completed", new BatchCounts(2, 1, 1), "file-out", "file-err");
        store().saveJob(done);

        assertThat(store().findJob("batch_res")).contains(done);
        assertThat(done.reservedTokens()).isEqualTo(5000);
        assertThat(done.errorFileId()).isEqualTo("file-err");
    }

    @Test
    void aJobIsSettledOnlyOnce() {
        store().saveJob(job("batch_settle", KEY, T0));

        assertThat(store().claimSettlement("batch_settle")).isTrue();
        assertThat(store().claimSettlement("batch_settle")).isFalse();
        assertThat(store().claimSettlement("missing")).isFalse();
    }

    @Test
    void unsettledJobsAreOldestFirstAndLeaveSettledOnesOut() {
        store().saveJob(job("batch_u_new", KEY, T0.plusSeconds(5)));
        store().saveJob(job("batch_u_old", KEY, T0));
        store().saveJob(job("batch_u_done", KEY, T0.plusSeconds(1)));
        store().claimSettlement("batch_u_done");

        assertThat(store().unsettledJobs(10)).extracting(BatchJob::id).containsExactly("batch_u_old", "batch_u_new");
        assertThat(store().unsettledJobs(1)).extracting(BatchJob::id).containsExactly("batch_u_old");
    }

    @Test
    void savingAJobAgainDoesNotUnsettleIt() {
        BatchJob job = job("batch_keep", KEY, T0);
        store().saveJob(job);
        store().claimSettlement("batch_keep");

        store().saveJob(job.withProgress("completed", new BatchCounts(1, 1, 0), "file-out"));

        assertThat(store().unsettledJobs(10)).extracting(BatchJob::id).doesNotContain("batch_keep");
        assertThat(store().claimSettlement("batch_keep")).isFalse();
    }

    @Test
    void aSettledJobKeepsItsUsageAndCost() {
        store().saveJob(job("batch_usage", KEY, T0));

        store().recordUsage("batch_usage", new com.aether.gateway.core.domain.batch.BatchUsage(120, 30, new java.math.BigDecimal("0.004500")));

        assertThat(store().usage("batch_usage")).get().satisfies(usage -> {
            assertThat(usage.inputTokens()).isEqualTo(120);
            assertThat(usage.outputTokens()).isEqualTo(30);
            assertThat(usage.costUsd()).isEqualByComparingTo("0.0045");
        });
        assertThat(store().usage("missing")).isEmpty();
    }
}
