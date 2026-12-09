package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import com.aether.gateway.registry.ProviderCredentialStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteProviderCredentialStoreTest extends ProviderCredentialStoreContract {

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteProviderCredentialStore store = new SqliteProviderCredentialStore(database);

    @Override
    protected ProviderCredentialStorePort store() {
        return store;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void credentialsSurviveARestart() {
        StoredProviderCredential openai = credential("openai", "k1", "Y2lwaGVy");
        store.create(openai);

        database.close();
        database = LiteSchema.open(dataDir);
        store = new SqliteProviderCredentialStore(database);

        assertThat(store.find("openai")).contains(openai);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-provider-credentials");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
