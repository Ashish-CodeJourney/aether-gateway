package com.aether.gateway.testkit;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-035: the POM TestKit publishes. JUnit and AssertJ are compileOnly,
 * so they must not appear: a consumer keeps whatever versions its own
 * build has, and nothing but the gateway core, the router and the
 * resilience library comes along.
 */
class TestKitPublishedPomTest {

    private static List<String> publishedDependencies() throws Exception {
        Path pom = Path.of(System.getProperty("aether.testkit.pom"));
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
                .map(dependency -> text(dependency, "groupId") + ":" + text(dependency, "artifactId") + ":" + text(dependency, "scope"))
                .toList();
    }

    private static String text(Element parent, String tag) {
        return parent.getElementsByTagName(tag).item(0).getTextContent();
    }

    @Test
    void publishesOnlyTheGatewayCoreTheRouterAndTheResilienceLibrary() throws Exception {
        assertThat(publishedDependencies()).containsExactlyInAnyOrder(
                "io.github.ashish-codejourney:aether-gateway-core:compile",
                "io.github.ashish-codejourney:aether-gateway-router:runtime",
                "io.github.resilience4j:resilience4j-circuitbreaker:runtime",
                "io.github.resilience4j:resilience4j-bulkhead:runtime");
    }

    @Test
    void publishesNoJUnitOrAssertJ() throws Exception {
        assertThat(publishedDependencies()).noneMatch(dependency -> dependency.startsWith("org.junit") || dependency.startsWith("org.assertj"));
    }
}
