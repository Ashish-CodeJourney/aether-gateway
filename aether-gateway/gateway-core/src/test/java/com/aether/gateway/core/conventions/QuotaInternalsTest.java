package com.aether.gateway.core.conventions;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** What the quota stores and the gateway share is public only because Java has no other way, and is no API. */
class QuotaInternalsTest {

    @Test
    void thePublishedJavadocLeavesThemOut() throws IOException {
        assertThat(Files.readString(Path.of("..", "build.gradle.kts"))).contains("exclude(\"com/aether/gateway/quota/internal/**\")");
    }
}
