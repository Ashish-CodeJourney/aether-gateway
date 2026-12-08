package com.aether.gateway.observability.audit;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuditChainTest {

    private static final String GENESIS = "0".repeat(64);
    private static final Instant TEN_FIFTEEN = Instant.parse("2026-12-08T10:15:00Z");
    private static final Instant TEN_FORTY = Instant.parse("2026-12-08T10:40:00Z");
    private static final Instant ELEVEN_FIVE = Instant.parse("2026-12-08T11:05:00Z");

    private static AuditChain chain(int maxRecords) {
        return AuditChain.start("audit/gw-1", maxRecords);
    }

    private static List<String> lines(AuditFile file) {
        return new String(file.body(), StandardCharsets.UTF_8).lines().toList();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void sealsRecordsOfOneHourIntoOneFileOnFlush() {
        AuditChain.Step first = chain(100).offer("{\"n\":1}", TEN_FIFTEEN);
        AuditChain.Step second = first.chain().offer("{\"n\":2}", TEN_FORTY);
        AuditChain.Step flushed = second.chain().flush();

        assertThat(first.sealed()).isEmpty();
        assertThat(second.sealed()).isEmpty();
        assertThat(flushed.sealed()).singleElement().satisfies(file -> {
            assertThat(file.objectKey()).isEqualTo("audit/gw-1/2026/12/08/10/0000000001.jsonl");
            assertThat(file.records()).isEqualTo(2);
            assertThat(file.previousSha256()).isEqualTo(GENESIS);
            assertThat(lines(file)).hasSize(4);
            assertThat(lines(file).get(1)).isEqualTo("{\"n\":1}");
            assertThat(lines(file).get(2)).isEqualTo("{\"n\":2}");
        });
    }

    @Test
    void fileChecksumCoversEverythingBeforeTheTrailerAndIsWrittenInIt() throws Exception {
        AuditFile file = chain(100).offer("{\"n\":1}", TEN_FIFTEEN).chain().flush().sealed().getFirst();
        List<String> lines = lines(file);
        String trailer = lines.getLast();
        byte[] body = file.body();
        byte[] covered = Arrays.copyOf(body, body.length - trailer.getBytes(StandardCharsets.UTF_8).length - 1);

        assertThat(file.sha256()).isEqualTo(sha256(covered));
        assertThat(trailer).isEqualTo("{\"type\":\"trailer\",\"records\":1,\"sha256\":\"" + file.sha256() + "\"}");
        assertThat(lines.getFirst()).isEqualTo("{\"type\":\"header\",\"sequence\":1,\"hour\":\"2026-12-08T10:00:00Z\",\"previousSha256\":\"" + GENESIS + "\"}");
    }

    @Test
    void aRecordInANewHourSealsThePreviousFileAndLinksTheNextOneToIt() {
        AuditChain.Step rolled = chain(100).offer("{\"n\":1}", TEN_FIFTEEN).chain().offer("{\"n\":2}", ELEVEN_FIVE);
        AuditFile first = rolled.sealed().getFirst();
        AuditFile second = rolled.chain().flush().sealed().getFirst();

        assertThat(rolled.sealed()).hasSize(1);
        assertThat(second.objectKey()).isEqualTo("audit/gw-1/2026/12/08/11/0000000002.jsonl");
        assertThat(second.previousSha256()).isEqualTo(first.sha256());
        assertThat(lines(second).getFirst()).contains("\"previousSha256\":\"" + first.sha256() + "\"");
    }

    @Test
    void rollsWhenAFileReachesItsRecordLimit() {
        AuditChain.Step full = chain(2).offer("{\"n\":1}", TEN_FIFTEEN).chain().offer("{\"n\":2}", TEN_FIFTEEN);

        assertThat(full.sealed()).singleElement().satisfies(file -> assertThat(file.records()).isEqualTo(2));
        assertThat(full.chain().flush().sealed()).isEmpty();
    }

    @Test
    void tickSealsTheOpenFileOnceItsHourHasEnded() {
        AuditChain open = chain(100).offer("{\"n\":1}", TEN_FIFTEEN).chain();

        assertThat(open.tick(TEN_FORTY).sealed()).isEmpty();
        assertThat(open.tick(ELEVEN_FIVE).sealed()).hasSize(1);
    }

    @Test
    void flushingAnEmptyChainSealsNothing() {
        assertThat(chain(100).flush().sealed()).isEmpty();
    }
}
