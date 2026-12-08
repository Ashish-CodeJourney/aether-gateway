package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CreatedApiKey;
import com.aether.gateway.quota.ApiKeyStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteApiKeyStoreTest extends ApiKeyStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-11-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteApiKeyStore store = new SqliteApiKeyStore(database, CLOCK);

    @Override
    protected ApiKeyStore store() {
        return new ApiKeyStore(store, store);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private void restart() {
        database.close();
        database = LiteSchema.open(dataDir);
        store = new SqliteApiKeyStore(database, CLOCK);
    }

    @Test
    void keysSurviveARestartWithEveryFieldIntact() {
        CreatedApiKey created = store.create("durable", List.of("b", "a"), 7, 3, 5_000L, 4_096);
        store.update(created.summary().id(), null, 9, null, null, null);
        ApiKeySummary before = store.list().getFirst();

        restart();

        assertThat(store.list()).containsExactly(before);
        assertThat(before.tags()).containsExactly("b", "a");
        assertThat(store.findByRawKey(created.rawKey())).contains(new ApiKeyContext(created.summary().id(), 9, 3, 5_000L, 4_096, List.of("b", "a")));
    }

    @Test
    void aDisabledOrDeletedKeyStaysThatWayAfterARestart() {
        CreatedApiKey disabled = store.create("disabled", List.of(), null, null, null, null);
        CreatedApiKey deleted = store.create("deleted", List.of(), null, null, null, null);
        store.update(disabled.summary().id(), false, null, null, null, null);
        store.delete(deleted.summary().id());

        restart();

        assertThat(store.findByRawKey(disabled.rawKey())).isEmpty();
        assertThat(store.findByRawKey(deleted.rawKey())).isEmpty();
        assertThat(store.list()).extracting(ApiKeySummary::id).containsExactly(disabled.summary().id());
    }

    @Test
    void theRawKeyItselfIsNeverWrittenToDisk() throws IOException {
        CreatedApiKey created = store.create("secret", List.of(), null, null, null, null);
        database.close();

        byte[] file = Files.readAllBytes(dataDir.resolve(SqliteDatabase.FILE_NAME));
        byte[] wal = Files.exists(dataDir.resolve(SqliteDatabase.FILE_NAME + "-wal"))
                ? Files.readAllBytes(dataDir.resolve(SqliteDatabase.FILE_NAME + "-wal"))
                : new byte[0];

        assertThat(new String(file, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(created.rawKey());
        assertThat(new String(wal, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain(created.rawKey());
        database = LiteSchema.open(dataDir);
    }

    @Test
    void registeringTheSameBootstrapKeyOnEveryStartKeepsOneKey() {
        ApiKeySummary first = store.registerBootstrapKey("bootstrap", "aeth_operator-chosen-key");

        restart();
        ApiKeySummary again = store.registerBootstrapKey("bootstrap", "aeth_operator-chosen-key");

        assertThat(again).isEqualTo(first);
        assertThat(store.list()).containsExactly(first);
        assertThat(store.findByRawKey("aeth_operator-chosen-key")).contains(new ApiKeyContext(first.id(), null, null, null));
    }

    @Test
    void togglingEnabledKeepsEveryLimit() {
        CreatedApiKey created = store.create("limited", List.of(), 7, 3, 5_000L, null);

        store.update(created.summary().id(), false, null, null, null, null);
        store.update(created.summary().id(), true, null, null, null, null);

        assertThat(store.findByRawKey(created.rawKey())).contains(new ApiKeyContext(created.summary().id(), 7, 3, 5_000L));
    }

    @Test
    void keysCreatedAtTheSameInstantStillListNewestFirst() {
        var first = store.create("first", List.of(), null, null, null, null);
        var second = store.create("second", List.of(), null, null, null, null);

        assertThat(store.list()).extracting(ApiKeySummary::id).containsExactly(second.summary().id(), first.summary().id());
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-lite-keys");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
