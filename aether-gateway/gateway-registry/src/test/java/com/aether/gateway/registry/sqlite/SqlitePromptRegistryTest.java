package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.registry.PromptRegistryContract;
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
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlitePromptRegistryTest extends PromptRegistryContract {

    private static final Instant NOW = Instant.parse("2026-11-01T09:00:00.123456Z");

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqlitePromptRegistry registry = new SqlitePromptRegistry(database, InstantSource.fixed(NOW));

    @Override
    protected PromptRegistryPort registry() {
        return registry;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private void restart() {
        database.close();
        database = LiteSchema.open(dataDir);
        registry = new SqlitePromptRegistry(database, InstantSource.fixed(NOW));
    }

    @Test
    void promptsVersionsAndAliasesSurviveARestart() {
        String id = registry.createPrompt("durable");
        List<ChatMessage> template = List.of(
                new ChatMessage("system", "Be terse."),
                new ChatMessage("user", "Hello {{name}} from {{place}}"));
        PromptVersion created = registry.createVersion("durable", template, Set.of("name", "place"), "{\"temperature\":0.2}");
        registry.setAlias("durable", "prod", 1);

        restart();

        assertThat(registry.findByNameAndVersion("durable", 1)).contains(created);
        assertThat(registry.findByNameAndAlias("durable", "prod")).contains(created);
        assertThat(created.promptId()).isEqualTo(id);
        assertThat(created.createdAt()).isEqualTo(NOW);
    }

    @Test
    void versionNumbersContinueAfterARestart() {
        registry.createPrompt("continued");
        registry.createVersion("continued", List.of(new ChatMessage("user", "v1")), Set.of(), null);

        restart();

        assertThat(registry.createVersion("continued", List.of(new ChatMessage("user", "v2")), Set.of(), null).version()).isEqualTo(2);
    }

    @Test
    void toolCallingTurnsInATemplateRoundTrip() {
        registry.createPrompt("tools");
        List<ChatMessage> template = List.of(
                new ChatMessage("assistant", "", List.of(new ToolCall("call-1", "function", "lookup", "{\"q\":\"x\"}")), null),
                new ChatMessage("tool", "42", List.of(), "call-1"));

        registry.createVersion("tools", template, Set.of(), null);

        assertThat(registry.findByNameAndVersion("tools", 1).orElseThrow().template()).isEqualTo(template);
    }

    @Test
    void aTakenNameIsRejectedWithAClearMessage() {
        registry.createPrompt("taken");

        assertThatThrownBy(() -> registry.createPrompt("taken"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A prompt named 'taken' already exists");
    }

    @Test
    void versionZeroNeverExists() {
        registry.createPrompt("numbered");
        registry.createVersion("numbered", List.of(new ChatMessage("user", "v1")), Set.of(), null);

        assertThat(registry.findByNameAndVersion("numbered", 0)).isEmpty();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-lite-prompts");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
