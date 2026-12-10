package com.aether.gateway.proxy.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ADR-010: lite mode states its limits once, loudly, at startup. */
class LiteModeStartupReportTest {

    @Test
    void theWarningListsEveryUnsupportedFeature() {
        String warning = LiteModeStartupReport.unsupportedFeaturesWarning(Map.of());

        assertThat(warning)
                .contains("single replica")
                .contains("restart")
                .contains("semantic cache")
                .contains("ring buffer")
                .contains("breaker hints")
                .contains("migrat");
        assertThat(warning).doesNotContain("Kubernetes");
    }

    @Test
    void inDurableModeTheWarningNamesTheDataFileInsteadOfResetsOnRestart() {
        String warning = LiteModeStartupReport.unsupportedFeaturesWarning(Map.of(), "/data");

        assertThat(warning)
                .contains("SQLite")
                .contains("/data")
                .contains("single replica")
                .contains("semantic cache")
                .doesNotContain("reset on every restart")
                .doesNotContain("in process memory");
    }

    @Test
    void aBlankDataDirectoryIsTheInMemoryWarning() {
        assertThat(LiteModeStartupReport.unsupportedFeaturesWarning(Map.of(), " "))
                .isEqualTo(LiteModeStartupReport.unsupportedFeaturesWarning(Map.of()));
    }

    @Test
    void theWarningIsLouderUnderKubernetes() {
        String warning = LiteModeStartupReport.unsupportedFeaturesWarning(Map.of("KUBERNETES_SERVICE_HOST", "10.0.0.1"));

        assertThat(warning).contains("Kubernetes").contains("replicas: 1").contains("Recreate");
    }

    @Test
    void theScrubbedWarningAnnouncesTheKeyWithoutCarryingIt() {
        String announcement = LiteModeStartupReport.generatedAdminKeyAnnouncement();

        assertThat(announcement)
                .contains("generated an admin key")
                .contains("AETHER_ADMIN_API_KEY")
                .contains("AETHER ADMIN KEY")
                .doesNotContain("aeth_");
    }

    @Test
    void theGeneratedAdminKeyIsPrintedOnceOnItsOwnUnscrubbedLine() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("aether.admin.api-key", "aeth_admin_example_key_0123456789")
                .withProperty(LiteAdminKeyEnvironmentPostProcessor.GENERATED_MARKER, "true");
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);

        new LiteModeStartupReport(environment, Map.of()).report(out);

        String printed = captured.toString(StandardCharsets.UTF_8);
        assertThat(printed).contains("AETHER ADMIN KEY: aeth_admin_example_key_0123456789");
        assertThat(printed).contains("AETHER_ADMIN_API_KEY");
        assertThat(printed.lines().filter(line -> line.contains("aeth_admin_example_key_0123456789")).count())
                .isEqualTo(1);
    }

    @Test
    void aConfiguredAdminKeyIsNotPrinted() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("aether.admin.api-key", "aeth_admin_configured_key_0123456789");
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(captured, true, StandardCharsets.UTF_8);

        new LiteModeStartupReport(environment, Map.of()).report(out);

        assertThat(captured.toString(StandardCharsets.UTF_8)).doesNotContain("aeth_admin_configured_key_0123456789");
    }
}
