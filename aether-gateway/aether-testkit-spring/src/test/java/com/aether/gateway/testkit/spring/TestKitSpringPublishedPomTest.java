package com.aether.gateway.testkit.spring;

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
 * ADR-044: the POM this module publishes brings the TestKit and nothing
 * an application may not already have: no starter for a Spring AI user,
 * no Spring AI for a starter user, and no version of Spring Boot, JUnit
 * or AssertJ of its own.
 */
class TestKitSpringPublishedPomTest {

    private static List<String> publishedDependencies() throws Exception {
        Path pom = Path.of(System.getProperty("aether.testkit.spring.pom"));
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
    void publishesTheTestKitAndTheRouterItRunsOn() throws Exception {
        assertThat(publishedDependencies()).containsExactlyInAnyOrder(
                "io.github.ashish-codejourney:aether-testkit:compile",
                "io.github.ashish-codejourney:aether-gateway-router:runtime");
    }
}
