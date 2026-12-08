package com.aether.gateway.starter;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StarterArchitectureTest {

    private static final JavaClasses STARTER = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.aether.gateway.starter");

    @Test
    void starterNeverDependsOnTheProxyOrAdminWebLayer() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.aether.gateway.starter..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.aether.gateway.proxy..",
                        "com.aether.gateway.admin..",
                        "org.springframework.web.reactive.result..",
                        "org.springframework.web.bind.annotation..",
                        "org.springframework.web.servlet..",
                        "org.springframework.boot.web..")
                .check(STARTER);
    }

    @Test
    void gatewayProxyIsNotOnTheStarterClasspath() {
        assertThat(getClass().getClassLoader().getResource("com/aether/gateway/proxy/config/GatewayConfig.class")).isNull();
    }

    @Test
    void starterDoesNotWrapSpringAiChatModels() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.aether.gateway.starter..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.ai..")
                .check(STARTER);
    }
}
