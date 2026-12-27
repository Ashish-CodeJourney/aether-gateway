package com.aether.gateway.springai;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the documentation in step with the module: every
 * {@code aether.spring-ai.*} property it binds is in the configuration
 * reference and in the guide, and the guide is reachable from the docs
 * site's sidebar.
 */
class SpringAiDocumentationTest {

    private static final Path REPO_ROOT = Path.of("..", "..");

    private static String read(String file) {
        try {
            return Files.readString(REPO_ROOT.resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Stream<String> propertiesOf(Class<?> type, String prefix) {
        return Arrays.stream(type.getRecordComponents()).flatMap(component -> {
            String name = prefix + "." + component.getName().replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase();
            return component.getType().isRecord() ? propertiesOf(component.getType(), name) : Stream.of(name);
        });
    }

    private static List<String> properties() {
        return propertiesOf(AetherSpringAiProperties.class, "aether.spring-ai").toList();
    }

    @Test
    void thePropertiesAreReadFromTheRecordThatBindsThem() {
        assertThat(properties()).contains(
                "aether.spring-ai.chat.options.model",
                "aether.spring-ai.chat.options.max-tokens",
                "aether.spring-ai.chat.options.top-p",
                "aether.spring-ai.embedding.options.dimensions");
    }

    @Test
    void everyPropertyIsInTheConfigurationReference() {
        String reference = read("docs/configuration.md");

        assertThat(properties()).allSatisfy(property -> assertThat(reference).contains("`" + property + "`"));
    }

    @Test
    void everyPropertyIsInTheGuide() {
        String guide = read("docs/guides/spring-ai.md");

        assertThat(properties()).allSatisfy(property -> assertThat(guide).contains("`" + property + "`"));
    }

    @Test
    void theGuideIsInTheSidebarOfTheDocsSite() {
        assertThat(read("docs-site/astro.config.mjs")).contains("link: '/docs/guides/spring-ai/'");
    }

    @Test
    void theDecisionRecordAndTheOneItSupersedesPointAtEachOther() {
        assertThat(read("docs/adr/037-spring-ai-chat-model-on-aether-routing.md")).contains("007-spring-ai-scope-embeddings-only.md");
        assertThat(read("docs/adr/007-spring-ai-scope-embeddings-only.md")).contains("037-spring-ai-chat-model-on-aether-routing.md");
    }
}
