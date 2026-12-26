package com.aether.gateway.testkit;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ADR-035: what TestKit may depend on. Each rule is also run against a
 * test class that breaks it, to prove the rule can fail.
 */
class TestKitArchitectureTest {

    private static final JavaClasses TESTKIT = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.aether.gateway.testkit");

    private static final ArchRule ONLY_THE_JUNIT_PACKAGE_USES_JUNIT = noClasses()
            .that().resideOutsideOfPackage("com.aether.gateway.testkit.junit..")
            .should().dependOnClassesThat().resideInAPackage("org.junit..");

    private static final ArchRule ONLY_THE_ASSERTJ_PACKAGE_USES_ASSERTJ = noClasses()
            .that().resideOutsideOfPackage("com.aether.gateway.testkit.assertj..")
            .should().dependOnClassesThat().resideInAPackage("org.assertj..");

    private static final ArchRule USES_ONLY_CORE_AND_ROUTER_OF_THE_GATEWAY = noClasses()
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.aether.gateway.proxy..",
                    "com.aether.gateway.admin..",
                    "com.aether.gateway.providers..",
                    "com.aether.gateway.cache..",
                    "com.aether.gateway.quota..",
                    "com.aether.gateway.observability..",
                    "com.aether.gateway.registry..",
                    "com.aether.gateway.sqlite..",
                    "com.aether.gateway.starter..",
                    "com.aether.gateway.mockprovider..");

    private static final ArchRule USES_NO_SPRING_REACTOR_OR_NETWORK_STACK = noClasses()
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..",
                    "reactor..",
                    "java.net.http..",
                    "io.netty..",
                    "okhttp3..")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("java.net.Socket")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("java.net.URLConnection")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("java.net.HttpURLConnection");

    private static JavaClasses just(Class<?> offender) {
        return new ClassFileImporter().importClasses(offender);
    }

    @Test
    void onlyTheJunitPackageUsesJUnitSoTheRestWorksWithAnyTestFramework() {
        ONLY_THE_JUNIT_PACKAGE_USES_JUNIT.check(TESTKIT);

        assertThatThrownBy(() -> ONLY_THE_JUNIT_PACKAGE_USES_JUNIT.check(just(MockLlmTest.class))).isInstanceOf(AssertionError.class);
    }

    @Test
    void onlyTheAssertjPackageUsesAssertJ() {
        ONLY_THE_ASSERTJ_PACKAGE_USES_ASSERTJ.check(TESTKIT);

        assertThatThrownBy(() -> ONLY_THE_ASSERTJ_PACKAGE_USES_ASSERTJ.check(just(MockLlmTest.class))).isInstanceOf(AssertionError.class);
    }

    @Test
    void dependsOnlyOnTheCoreAndRouterModules() {
        USES_ONLY_CORE_AND_ROUTER_OF_THE_GATEWAY.check(TESTKIT);

        assertThatThrownBy(() -> USES_ONLY_CORE_AND_ROUTER_OF_THE_GATEWAY.check(just(RealAdapterParityTest.class)))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void usesNoSpringReactorOrNetworkStack() {
        USES_NO_SPRING_REACTOR_OR_NETWORK_STACK.check(TESTKIT);

        assertThatThrownBy(() -> USES_NO_SPRING_REACTOR_OR_NETWORK_STACK.check(just(RealAdapterParityTest.class)))
                .isInstanceOf(AssertionError.class);
    }
}
