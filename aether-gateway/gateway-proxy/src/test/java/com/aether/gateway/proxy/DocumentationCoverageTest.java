package com.aether.gateway.proxy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the reference docs in step with the code: every metric the
 * gateway registers must appear in the metrics reference of
 * docs/usage.md, every AETHER_* environment variable and aether.*
 * property it reads must appear in docs/configuration.md, and every
 * sidebar link of the docs site must resolve to a page. Every
 * integration guide links to a runnable example that CI exercises
 * against a lite gateway, or says plainly that it is unverified.
 */
class DocumentationCoverageTest {

    private static final Path REPO_ROOT = Path.of("..", "..");
    private static final Path GRADLE_ROOT = REPO_ROOT.resolve("aether-gateway");
    private static final String METRICS_HEADING = "### Metrics reference";

    private static final Set<String> NOT_DOCUMENTED_ENV_VARS = Set.of(
            "AETHER_BENCH_RESULTS_DIR");

    private static final Pattern METER = Pattern.compile(
            "(?:Counter|Timer|DistributionSummary|LongTaskTimer)\\.builder\\(\"([^\"]+)\"|\\.gauge\\(\"([^\"]+)\"");
    private static final Pattern ENV_VAR = Pattern.compile("\\bAETHER_[A-Z0-9_]*[A-Z0-9]\\b");
    private static final Pattern PROPERTY = Pattern.compile(
            "(?:\\$\\{|(?:bind|getProperty)\\(\")(aether\\.[a-z0-9.-]+)");
    private static final Pattern SIDEBAR_LINK = Pattern.compile("link:\\s*'(/[^'#]*)");
    private static final Pattern EXAMPLE_LINK = Pattern.compile(
            "https://github\\.com/Ashish-CodeJourney/aether-gateway/blob/trunk/(examples/integrations/[^)\\s#]+)");
    private static final String UNVERIFIED_MARKER = "Unverified:";

    @Test
    void everyRegisteredMetricIsInTheMetricsReference() {
        String reference = metricsReference();
        Set<String> missing = new TreeSet<>();
        mainSources(".java").forEach(file -> {
            Matcher m = METER.matcher(read(file));
            while (m.find()) {
                String name = (m.group(1) != null ? m.group(1) : m.group(2)).replace('.', '_');
                if (!reference.contains(name)) {
                    missing.add(name);
                }
            }
        });
        assertThat(missing).as("metrics missing from the metrics reference in docs/usage.md").isEmpty();
    }

    @Test
    void everyEnvironmentVariableIsInTheConfigurationReference() {
        String reference = read(REPO_ROOT.resolve("docs/configuration.md"));
        Set<String> missing = new TreeSet<>();
        Stream.concat(mainSources(".java"), Stream.concat(mainSources(".yml"), mainSources(".yaml"))).forEach(file -> {
            Matcher m = ENV_VAR.matcher(read(file));
            while (m.find()) {
                if (!NOT_DOCUMENTED_ENV_VARS.contains(m.group()) && !reference.contains("`" + m.group() + "`")) {
                    missing.add(m.group());
                }
            }
        });
        assertThat(missing).as("environment variables missing from docs/configuration.md").isEmpty();
    }

    @Test
    void everyGatewayPropertyIsInTheConfigurationReference() {
        String reference = read(REPO_ROOT.resolve("docs/configuration.md"));
        Set<String> missing = new TreeSet<>();
        Stream.concat(mainSources(".java"), mainSources(".yml")).forEach(file -> {
            Matcher m = PROPERTY.matcher(read(file));
            while (m.find()) {
                if (!reference.contains("`" + m.group(1) + "`")) {
                    missing.add(m.group(1));
                }
            }
        });
        assertThat(missing).as("aether.* properties missing from docs/configuration.md").isEmpty();
    }

    @Test
    void everySidebarLinkResolvesToAPage() {
        Path content = REPO_ROOT.resolve("docs-site/src/content/docs");
        Matcher m = SIDEBAR_LINK.matcher(read(REPO_ROOT.resolve("docs-site/astro.config.mjs")));
        Set<String> broken = new TreeSet<>();
        while (m.find()) {
            String slug = m.group(1).replaceAll("^/|/$", "");
            List<Path> candidates = List.of(
                    content.resolve(slug + ".md"), content.resolve(slug + ".mdx"),
                    content.resolve(slug).resolve("index.md"), content.resolve(slug).resolve("index.mdx"));
            if (candidates.stream().noneMatch(Files::isRegularFile)) {
                broken.add(m.group(1));
            }
        }
        assertThat(broken).as("sidebar links in docs-site/astro.config.mjs with no page").isEmpty();
    }

    @Test
    void everyIntegrationGuideIsBackedByARunnableExampleOrMarkedUnverified() {
        Path guides = REPO_ROOT.resolve("docs/integrations");
        assertThat(guides).as("docs/integrations holds the integration guides").isDirectory();
        Set<String> unbacked = new TreeSet<>();
        walk(guides)
                .filter(p -> p.toString().endsWith(".md") && !p.getFileName().toString().equals("index.md"))
                .forEach(guide -> {
                    String text = read(guide);
                    Matcher example = EXAMPLE_LINK.matcher(text);
                    boolean backed = false;
                    while (example.find()) {
                        assertThat(REPO_ROOT.resolve(example.group(1)))
                                .as(guide.getFileName() + " links to an example that exists").exists();
                        backed = true;
                    }
                    if (!backed && !text.contains(UNVERIFIED_MARKER)) {
                        unbacked.add(guide.getFileName().toString());
                    }
                });
        assertThat(unbacked)
                .as("integration guides with neither a link to examples/integrations nor '" + UNVERIFIED_MARKER + "'")
                .isEmpty();
    }

    @Test
    void theDocsSiteHasAnIntegrationsSection() {
        assertThat(read(REPO_ROOT.resolve("docs-site/astro.config.mjs")))
                .contains("label: 'Integrations'")
                .contains("link: '/docs/integrations/'");
    }

    private static String metricsReference() {
        String usage = read(REPO_ROOT.resolve("docs/usage.md"));
        int start = usage.indexOf(METRICS_HEADING);
        assertThat(start).as("docs/usage.md has a '" + METRICS_HEADING + "' section").isNotNegative();
        int end = usage.indexOf("\n## ", start);
        int nextSibling = usage.indexOf("\n### ", start + METRICS_HEADING.length());
        int stop = Stream.of(end, nextSibling).filter(i -> i >= 0).min(Integer::compare).orElse(usage.length());
        return usage.substring(start, stop);
    }

    private static Stream<Path> mainSources(String extension) {
        try (Stream<Path> modules = Files.list(GRADLE_ROOT)) {
            List<Path> roots = modules
                    .filter(p -> p.getFileName().toString().startsWith("gateway-"))
                    .map(p -> p.resolve("src/main"))
                    .filter(Files::isDirectory)
                    .toList();
            return roots.stream().flatMap(root -> walk(root).filter(p -> p.toString().endsWith(extension)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Stream<Path> walk(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
