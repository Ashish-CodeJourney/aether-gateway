package com.aether.gateway.springai;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** ADR-037: what this module is allowed to know about. */
class AetherSpringAiArchitectureTest {

    private static final JavaClasses MODULE = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.aether.gateway.springai");

    @Test
    void theModuleIsNotEmpty() {
        assertThat(MODULE).hasSizeGreaterThan(5);
    }

    @Test
    void ofTheGatewayItUsesTheCoreOnly() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.aether.gateway.springai..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.aether.gateway.starter..",
                        "com.aether.gateway.router..",
                        "com.aether.gateway.providers..",
                        "com.aether.gateway.cache..",
                        "com.aether.gateway.quota..",
                        "com.aether.gateway.observability..",
                        "com.aether.gateway.proxy..",
                        "com.aether.gateway.admin..",
                        "com.aether.gateway.testkit..")
                .check(MODULE);
    }

    @Test
    void itHasNoCodeForAnyOneProvider() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.aether.gateway.springai..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.ai.openai..",
                        "org.springframework.ai.anthropic..",
                        "org.springframework.ai.ollama..",
                        "org.springframework.ai.azure..",
                        "org.springframework.ai.bedrock..",
                        "org.springframework.ai.vertexai..",
                        "org.springframework.ai.google..",
                        "org.springframework.ai.mistralai..",
                        "org.springframework.ai.deepseek..")
                .check(MODULE);
    }

    @Test
    void onlyTheAutoConfigurationAndItsPropertiesUseSpringBoot() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.aether.gateway.springai..")
                .and().haveNameNotMatching(".*\\.AetherSpringAi(AutoConfiguration|Properties).*")
                .should().dependOnClassesThat().resideInAPackage("org.springframework.boot..")
                .check(MODULE);
    }
}
