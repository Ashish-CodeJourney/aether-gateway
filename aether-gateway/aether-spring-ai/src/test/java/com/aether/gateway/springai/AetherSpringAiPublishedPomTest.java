package com.aether.gateway.springai;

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
 * ADR-037: the POM this module publishes. It brings the gateway core's
 * ports and Spring AI's model API, and nothing that decides for the
 * application: no starter, no Spring Boot, no provider client, no
 * ChatClient, no test library.
 */
class AetherSpringAiPublishedPomTest {

    private static List<String> publishedDependencies() throws Exception {
        Path pom = Path.of(System.getProperty("aether.springai.pom"));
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
    void publishesTheGatewayCoreSpringAisModelApiAndItsExceptionTypes() throws Exception {
        assertThat(publishedDependencies()).containsExactlyInAnyOrder(
                "io.github.ashish-codejourney:aether-gateway-core:compile",
                "org.springframework.ai:spring-ai-model:compile",
                "org.springframework.ai:spring-ai-retry:compile",
                "tools.jackson.core:jackson-databind:runtime");
    }

    @Test
    void publishesNoStarterNoSpringBootAndNoTestLibrary() throws Exception {
        assertThat(publishedDependencies()).noneMatch(dependency -> dependency.contains("aether-spring-boot-starter")
                || dependency.contains("aether-testkit")
                || dependency.startsWith("org.springframework.boot")
                || dependency.startsWith("org.junit")
                || dependency.startsWith("org.assertj"));
    }
}
