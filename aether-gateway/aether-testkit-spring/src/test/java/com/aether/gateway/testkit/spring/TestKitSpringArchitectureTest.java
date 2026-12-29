package com.aether.gateway.testkit.spring;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** ADR-044: the two uses stay apart, so that neither needs the other's libraries, and the module names no provider. */
class TestKitSpringArchitectureTest {

    private static final String SPRING_AI_CLASSES = ".*\\.(ChatModelCassettes.*|CassetteChatModel.*|RecordedPrompts.*|RecordedAnswers.*|LiveMessages.*)";
    private static final String STARTER_CLASSES = ".*\\.(GatewaySlice.*|ApplicationRouting.*|TestRouting.*|OutOfReachProvider.*|RoutingBeans.*)";

    private static final JavaClasses MODULE = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.aether.gateway.testkit.spring");

    @Test
    void onlyTheCassettesOfChatModelsUseSpringAi() {
        ArchRuleDefinition.noClasses().that().haveNameNotMatching(SPRING_AI_CLASSES)
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.ai..", "reactor..", "tools.jackson..")
                .check(MODULE);
    }

    @Test
    void onlyTheGatewaySliceUsesTheStarterAndTheRouter() {
        ArchRuleDefinition.noClasses().that().haveNameNotMatching(STARTER_CLASSES)
                .should().dependOnClassesThat().resideInAnyPackage("com.aether.gateway.starter..", "com.aether.gateway.router..", "io.github.resilience4j..")
                .check(MODULE);
    }

    @Test
    void nothingIsWrittenForOneProvider() {
        ArchRuleDefinition.noClasses()
                .should().dependOnClassesThat().resideInAnyPackage("com.aether.gateway.providers..", "org.springframework.ai.openai..",
                        "org.springframework.ai.anthropic..", "org.springframework.ai.mistralai..", "org.springframework.ai.deepseek..",
                        "org.springframework.ai.ollama..", "org.springframework.ai.google..")
                .check(MODULE);
    }

    @Test
    void noStateIsStatic() {
        ArchRuleDefinition.fields().that().areStatic().should().beFinal().check(MODULE);
    }

    @Test
    void theAnnotationsAreTheWholePublicApi() {
        assertThat(MODULE.stream().filter(type -> type.isTopLevelClass() && type.getModifiers().contains(JavaModifier.PUBLIC)).map(type -> type.getSimpleName()))
                .containsExactlyInAnyOrder("AetherSpringTest", "SpringAiCassettes", "AetherCassette");
    }
}
