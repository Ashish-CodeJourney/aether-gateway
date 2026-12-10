package com.aether.gateway.proxy.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

import java.io.PrintStream;
import java.util.Map;

/**
 * ADR-010: lite mode states what it does not do, once, as a WARN at
 * startup - louder when it can tell it is running under Kubernetes,
 * where scaling past one replica or a rolling deploy is one edit away.
 * If the admin key was generated for this run, it is logged here, once.
 */
public class LiteModeStartupReport {

    private static final Logger log = LoggerFactory.getLogger(LiteModeStartupReport.class);

    private final Environment environment;
    private final Map<String, String> processEnvironment;

    public LiteModeStartupReport(Environment environment, Map<String, String> processEnvironment) {
        this.environment = environment;
        this.processEnvironment = processEnvironment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void report() {
        report(System.out);
    }

    void report(PrintStream out) {
        log.warn(unsupportedFeaturesWarning(processEnvironment, environment.getProperty(LiteDataDirCondition.PROPERTY, "")));
        if (environment.getProperty(LiteAdminKeyEnvironmentPostProcessor.GENERATED_MARKER, Boolean.class, false)) {
            log.warn(generatedAdminKeyAnnouncement());
            String generatedAdminKey = environment.getProperty("aether.admin.api-key");
            if (generatedAdminKey != null && !generatedAdminKey.isBlank()) {
                out.println(generatedAdminKeyLine(generatedAdminKey));
            }
        }
    }

    private static final String IN_MEMORY_WARNING = """
            Aether is running in LITE mode: every store is in process memory. Not supported in lite mode: \
            (1) more than a single replica, or overlapping rolling deploys - limits are enforced per process; \
            (2) durability - API keys, prompts, the request log and monthly budgets reset on every restart, \
            so a restart can allow budget overspend (set AETHER_LITE_DATA_DIR to keep them); \
            (3) the semantic cache - caching is exact-match only; \
            (4) usage history beyond the in-memory ring buffer of recent requests; \
            (5) breaker hints shared between replicas; \
            (6) migrating lite data to full mode. \
            Use full mode (Postgres + Redis) for anything you cannot afford to lose.""";

    static String unsupportedFeaturesWarning(Map<String, String> processEnvironment) {
        return unsupportedFeaturesWarning(processEnvironment, "");
    }

    static String unsupportedFeaturesWarning(Map<String, String> processEnvironment, String dataDir) {
        String warning = dataDir == null || dataDir.isBlank() ? IN_MEMORY_WARNING : durableWarning(dataDir);
        if (!processEnvironment.containsKey("KUBERNETES_SERVICE_HOST")) {
            return warning;
        }
        return "!!! " + warning + " Running under Kubernetes: keep replicas: 1 and use the Recreate deployment strategy, "
                + "or switch to full mode. !!!";
    }

    private static String durableWarning(String dataDir) {
        return """
                Aether is running in durable LITE mode: stores persist to an embedded SQLite file in %s. \
                Not supported in lite mode: \
                (1) more than a single replica, overlapping rolling deploys, or two gateways sharing that \
                directory - limits are enforced per process; \
                (2) the semantic cache - caching is exact-match only; \
                (3) usage history beyond the most recent requests kept in the request log; \
                (4) breaker hints shared between replicas; \
                (5) migrating lite data to full mode.""".formatted(dataDir);
    }

    static String generatedAdminKeyAnnouncement() {
        return "No AETHER_ADMIN_API_KEY was set, so this run generated an admin key. "
                + "It is printed once below, on the unscrubbed \"AETHER ADMIN KEY\" line (valid until restart); "
                + "set AETHER_ADMIN_API_KEY to choose a stable one.";
    }

    /** The one startup line that carries the generated key verbatim; the log scrubber never sees it. */
    static String generatedAdminKeyLine(String adminKey) {
        return "AETHER ADMIN KEY: " + adminKey
                + " - generated for this run because AETHER_ADMIN_API_KEY was not set; valid until restart.";
    }
}
