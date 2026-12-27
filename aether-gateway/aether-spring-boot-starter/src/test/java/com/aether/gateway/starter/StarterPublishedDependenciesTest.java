package com.aether.gateway.starter;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-035: an application that adds the starter must not get a test
 * library with it. Checks the POM the starter publishes and the runtime
 * classpath it resolves to, both handed over by the build.
 */
class StarterPublishedDependenciesTest {

    private static List<String> testLibrariesIn(Collection<String> coordinates) {
        return coordinates.stream()
                .filter(coordinate -> coordinate.startsWith("org.junit")
                        || coordinate.startsWith("org.assertj")
                        || coordinate.contains("aether-testkit"))
                .toList();
    }

    private static List<String> publishedPomDependencies() throws Exception {
        Path pom = Path.of(System.getProperty("aether.starter.pom"));
        Element project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        NodeList declared = project.getElementsByTagName("dependency");
        return IntStream.range(0, declared.getLength())
                .mapToObj(index -> (Element) declared.item(index))
                .map(dependency -> text(dependency, "groupId") + ":" + text(dependency, "artifactId"))
                .toList();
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
        Path pom = Path.of(System.getProperty("aether.starter.pom"));
        Element project = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        NodeList children = project.getChildNodes();
        Element dependencies = IntStream.range(0, children.getLength())
                .mapToObj(children::item)
                .filter(node -> node.getNodeType() == Node.ELEMENT_NODE && node.getNodeName().equals("dependencies"))
                .map(Element.class::cast)
                .findFirst()
                .orElseThrow();
        NodeList declared = dependencies.getElementsByTagName("dependency");
        return IntStream.range(0, declared.getLength())
                .mapToObj(index -> (Element) declared.item(index))
                .map(dependency -> text(dependency, "groupId") + ":" + text(dependency, "artifactId"))
                .toList();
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
}
