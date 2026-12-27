package com.aether.gateway.starter;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an application gets on its classpath when it adds the starter.
 * Checks the POM the starter publishes and the runtime classpath it
 * resolves to, both handed over by the build.
 *
 * <ul>
 * <li>No test library (ADR-035) and no Spring AI (ADR-037).
 * <li>No JDBC driver and no database client: the starter wires in-memory
 * stores only, and the durable stores of the internal modules it reuses
 * must not ride along.
 * <li>Nothing from a library family the guide does not list, so a new
 * transitive dependency is a decision and not an accident.
 * </ul>
 */
class StarterPublishedDependenciesTest {

    private static final String AETHER_GROUP = "io.github.ashish-codejourney";

    private static final List<String> DATABASE_CLIENT_MARKERS = List.of(
            "jdbc", "r2dbc", "sqlite", "postgres", "mysql", "mariadb", "h2database", "hsqldb", "derby", "oracle", "sqlserver",
            "hikari", "redis", "lettuce", "jedis", "mongo", "cassandra", "flyway", "liquibase", "spring-data", "pgvector");

    /** What the internal modules declare for the gateway's durable stores and its embedding model, kept away from the application. */
    private static final List<String> EXCLUDED_FROM_EVERY_DEPENDENCY = List.of(
            "org.xerial:sqlite-jdbc",
            "org.postgresql:postgresql",
            "org.springframework.boot:spring-boot-starter-jdbc",
            "org.springframework.boot:spring-boot-starter-data-redis",
            "org.springframework.ai:spring-ai-transformers");

    /** A library family as the guide names it, and the group ids it covers. */
    private record LibraryFamily(String nameInTheGuide, List<String> groups) {

        boolean covers(String coordinate) {
            return groups.stream().anyMatch(group -> coordinate.startsWith(group + ":"));
        }
    }

    private static final List<LibraryFamily> LIBRARY_FAMILIES = List.of(
            new LibraryFamily("Aether's own modules", List.of(AETHER_GROUP)),
            new LibraryFamily("Spring Framework", List.of("org.springframework", "aopalliance", "commons-logging")),
            new LibraryFamily("Spring Boot", List.of("org.springframework.boot")),
            new LibraryFamily("Reactor", List.of("io.projectreactor", "org.reactivestreams")),
            new LibraryFamily("Resilience4j", List.of("io.github.resilience4j")),
            new LibraryFamily("Micrometer", List.of("io.micrometer", "org.hdrhistogram")),
            new LibraryFamily("Jackson", List.of("tools.jackson.core", "com.fasterxml.jackson.core")),
            new LibraryFamily("SnakeYAML", List.of("org.yaml")),
            new LibraryFamily("SLF4J", List.of("org.slf4j")),
            new LibraryFamily("JSpecify", List.of("org.jspecify")));

    private static boolean isAetherModule(String coordinate) {
        return coordinate.startsWith("project '") || coordinate.startsWith(AETHER_GROUP + ":");
    }

    private static List<String> databaseClientsIn(Collection<String> coordinates) {
        return coordinates.stream()
                .filter(coordinate -> !isAetherModule(coordinate))
                .filter(coordinate -> DATABASE_CLIENT_MARKERS.stream().anyMatch(coordinate.toLowerCase(Locale.ROOT)::contains))
                .toList();
    }

    private static List<String> outsideTheListedFamilies(Collection<String> coordinates) {
        return coordinates.stream()
                .filter(coordinate -> !isAetherModule(coordinate))
                .filter(coordinate -> LIBRARY_FAMILIES.stream().noneMatch(family -> family.covers(coordinate)))
                .toList();
    }

    private static Map<String, List<String>> exclusionsByDeclaredDependency() throws Exception {
        return declaredDependencyElements().stream().collect(Collectors.toMap(
                StarterPublishedDependenciesTest::coordinate,
                dependency -> elements(dependency, "exclusion").stream().map(StarterPublishedDependenciesTest::coordinate).toList()));
    }

    private static String classpathSectionOfTheGuide() throws Exception {
        String guide = Files.readString(Path.of(System.getProperty("aether.starter.guide")));
        int start = guide.indexOf("## What it adds to your classpath");
        assertThat(start).as("the guide has a section named \"What it adds to your classpath\"").isNotNegative();
        int end = guide.indexOf("\n## ", start + 1);
        return end < 0 ? guide.substring(start) : guide.substring(start, end);
    }

    private static List<String> testLibrariesIn(Collection<String> coordinates) {
        return coordinates.stream()
                .filter(coordinate -> coordinate.startsWith("org.junit")
                        || coordinate.startsWith("org.assertj")
                        || coordinate.contains("aether-testkit"))
                .toList();
    }

    private static List<String> publishedPomDependencies() throws Exception {
        return publishedDependencyElements().stream().map(StarterPublishedDependenciesTest::coordinate).toList();
    }

    private static List<Element> publishedDependencyElements() throws Exception {
        Path pom = Path.of(System.getProperty("aether.starter.pom"));
        Element project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        return elements(project, "dependency");
    }

    private static List<Element> elements(Element parent, String tag) {
        NodeList found = parent.getElementsByTagName(tag);
        return IntStream.range(0, found.getLength()).mapToObj(index -> (Element) found.item(index)).toList();
    }

    private static String coordinate(Element dependencyOrExclusion) {
        return text(dependencyOrExclusion, "groupId") + ":" + text(dependencyOrExclusion, "artifactId");
    }

    private static String text(Element parent, String tag) {
        return parent.getElementsByTagName(tag).item(0).getTextContent();
    }

    private static List<String> runtimeClasspath() throws Exception {
        return Files.readAllLines(Path.of(System.getProperty("aether.starter.runtimeClasspath")));
    }

    @Test
    void thePublishedPomDeclaresNoTestLibrary() throws Exception {
        assertThat(publishedPomDependencies()).contains("io.github.ashish-codejourney:aether-gateway-core");
        assertThat(testLibrariesIn(publishedPomDependencies())).isEmpty();
    }

    @Test
    void theRuntimeClasspathHoldsNoTestLibraryEvenTransitively() throws Exception {
        assertThat(runtimeClasspath()).contains("project ':gateway-core'").hasSizeGreaterThan(20);
        assertThat(testLibrariesIn(runtimeClasspath())).isEmpty();
    }

    private static List<String> springAiIn(Collection<String> coordinates) {
        return coordinates.stream()
                .filter(coordinate -> coordinate.startsWith("org.springframework.ai") || coordinate.contains("aether-spring-ai"))
                .toList();
    }

    /**
     * The dependencies the POM declares, without its dependencyManagement
     * section: the BOMs imported there set versions and add nothing to an
     * application's classpath.
     */
    private static List<String> declaredPomDependencies() throws Exception {
        return declaredDependencyElements().stream().map(StarterPublishedDependenciesTest::coordinate).toList();
    }

    private static List<Element> declaredDependencyElements() throws Exception {
        Path pom = Path.of(System.getProperty("aether.starter.pom"));
        Element project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        NodeList children = project.getChildNodes();
        Element dependencies = IntStream.range(0, children.getLength())
                .mapToObj(children::item)
                .filter(node -> node.getNodeType() == Node.ELEMENT_NODE && node.getNodeName().equals("dependencies"))
                .map(Element.class::cast)
                .findFirst()
                .orElseThrow();
        return elements(dependencies, "dependency");
    }

    /** ADR-037: Spring AI support is the optional aether-spring-ai artifact; the starter never brings Spring AI itself. */
    @Test
    void thePublishedPomDeclaresNoSpringAi() throws Exception {
        assertThat(declaredPomDependencies()).contains("io.github.ashish-codejourney:aether-gateway-core");
        assertThat(springAiIn(declaredPomDependencies())).isEmpty();
    }

    @Test
    void theRuntimeClasspathHoldsNoSpringAiEvenTransitively() throws Exception {
        assertThat(springAiIn(runtimeClasspath())).isEmpty();
    }

    @Test
    void theCheckRecognisesSpringAiAndTheSpringAiModule() {
        assertThat(springAiIn(List.of(
                "org.springframework:spring-web:7.0.0",
                "org.springframework.ai:spring-ai-model:2.0.0",
                "org.springframework.ai:spring-ai-transformers:2.0.0",
                "io.github.ashish-codejourney:aether-spring-ai",
                "project ':aether-spring-ai'",
                "project ':gateway-core'")))
                .containsExactly(
                        "org.springframework.ai:spring-ai-model:2.0.0",
                        "org.springframework.ai:spring-ai-transformers:2.0.0",
                        "io.github.ashish-codejourney:aether-spring-ai",
                        "project ':aether-spring-ai'");
    }

    @Test
    void theCheckRecognisesJUnitAssertJAndTheTestKit() {
        assertThat(testLibrariesIn(List.of(
                "org.springframework:spring-web:7.0.0",
                "org.junit.jupiter:junit-jupiter-api:5.11.4",
                "org.junit.platform:junit-platform-commons:1.11.4",
                "org.assertj:assertj-core:3.26.3",
                "io.github.ashish-codejourney:aether-testkit",
                "project ':aether-testkit'",
                "project ':gateway-core'")))
                .containsExactly(
                        "org.junit.jupiter:junit-jupiter-api:5.11.4",
                        "org.junit.platform:junit-platform-commons:1.11.4",
                        "org.assertj:assertj-core:3.26.3",
                        "io.github.ashish-codejourney:aether-testkit",
                        "project ':aether-testkit'");
    }

    @Test
    void theRuntimeClasspathHoldsNoJdbcDriverOrDatabaseClientEvenTransitively() throws Exception {
        assertThat(databaseClientsIn(runtimeClasspath())).isEmpty();
    }

    @Test
    void noJdbcDriverIsRegisteredWhenTheStarterIsOnTheClasspath() {
        assertThat(ServiceLoader.load(Driver.class).stream().map(driver -> driver.type().getName())).isEmpty();
    }

    @Test
    void thePublishedPomDeclaresNoDatabaseClientAndKeepsThoseOfItsModulesAwayFromTheApplication() throws Exception {
        assertThat(databaseClientsIn(declaredPomDependencies())).isEmpty();
        assertThat(exclusionsByDeclaredDependency()).isNotEmpty().allSatisfy((dependency, exclusions) ->
                assertThat(exclusions).as("exclusions of %s", dependency).containsAll(EXCLUDED_FROM_EVERY_DEPENDENCY));
    }

    @Test
    void theRuntimeClasspathHoldsOnlyLibraryFamiliesTheGuideLists() throws Exception {
        assertThat(outsideTheListedFamilies(runtimeClasspath())).isEmpty();
    }

    @Test
    void theGuideNamesEveryLibraryFamilyTheStarterBrings() throws Exception {
        List<String> runtimeClasspath = runtimeClasspath();
        String section = classpathSectionOfTheGuide();

        assertThat(LIBRARY_FAMILIES)
                .filteredOn(family -> runtimeClasspath.stream().anyMatch(family::covers) || family.groups().contains(AETHER_GROUP))
                .extracting(LibraryFamily::nameInTheGuide)
                .allSatisfy(name -> assertThat(section).contains(name));
        assertThat(section).contains("JDBC driver");
    }

    @Test
    void theChecksRecogniseDriversPoolsDatabaseClientsAndUnlistedLibraries() {
        List<String> coordinates = List.of(
                "org.springframework:spring-web:7.0.0",
                "org.springframework.boot:spring-boot-autoconfigure:4.1.0",
                "org.xerial:sqlite-jdbc:3.53.2.0",
                "org.postgresql:postgresql:42.7.4",
                "com.zaxxer:HikariCP:6.0.0",
                "org.springframework:spring-jdbc:7.0.0",
                "org.springframework.boot:spring-boot-starter-data-redis:4.1.0",
                "io.lettuce:lettuce-core:6.5.0",
                "com.microsoft.onnxruntime:onnxruntime:1.19.0",
                "org.springframework.ai:spring-ai-transformers:2.0.0",
                "io.github.ashish-codejourney:aether-gateway-sqlite",
                "project ':gateway-sqlite'");

        assertThat(databaseClientsIn(coordinates)).containsExactly(
                "org.xerial:sqlite-jdbc:3.53.2.0",
                "org.postgresql:postgresql:42.7.4",
                "com.zaxxer:HikariCP:6.0.0",
                "org.springframework:spring-jdbc:7.0.0",
                "org.springframework.boot:spring-boot-starter-data-redis:4.1.0",
                "io.lettuce:lettuce-core:6.5.0");
        assertThat(outsideTheListedFamilies(coordinates)).containsExactly(
                "org.xerial:sqlite-jdbc:3.53.2.0",
                "org.postgresql:postgresql:42.7.4",
                "com.zaxxer:HikariCP:6.0.0",
                "io.lettuce:lettuce-core:6.5.0",
                "com.microsoft.onnxruntime:onnxruntime:1.19.0",
                "org.springframework.ai:spring-ai-transformers:2.0.0");
    }
}
