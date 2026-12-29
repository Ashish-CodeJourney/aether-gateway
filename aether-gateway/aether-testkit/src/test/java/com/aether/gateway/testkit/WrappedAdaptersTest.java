package com.aether.gateway.testkit;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.credentials.BringYourOwnKeyProviderAdapter;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The router asks an adapter what else it is, such as one that is built by
 * its first call. An adapter wrapped around another has to pass every such
 * question on, or what the wrapped one is goes unnoticed.
 */
class WrappedAdaptersTest {

    /** It is what a provider's factory builds, so it is behind an adapter that is built late and never in front of one. */
    private static final Set<String> NEVER_AROUND_A_LATE_ONE = Set.of(BringYourOwnKeyProviderAdapter.class.getName());

    private static final JavaClasses GATEWAY = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("com.aether.gateway");

    private static List<JavaClass> adapters() {
        return GATEWAY.stream().filter(type -> !type.isInterface() && type.isAssignableTo(ProviderAdapter.class)).toList();
    }

    private static boolean wrapsAnother(JavaClass adapter) {
        return adapter.getFields().stream().anyMatch(field -> field.getRawType().isEquivalentTo(ProviderAdapter.class))
                && adapter.getConstructors().stream().anyMatch(constructor -> constructor.getRawParameterTypes().stream()
                        .anyMatch(type -> type.isEquivalentTo(ProviderAdapter.class)));
    }

    /** What the router can ask an adapter besides the port's own methods. The TestKit's own are asked before it wraps an adapter. */
    private static Set<JavaClass> capabilitiesTheRouterKnows() {
        return adapters().stream().flatMap(adapter -> adapter.getAllRawInterfaces().stream())
                .filter(Predicate.not(type -> type.isEquivalentTo(ProviderAdapter.class)))
                .filter(type -> type.getPackageName().startsWith("com.aether.gateway.core") || type.getPackageName().startsWith("com.aether.gateway.router"))
                .collect(Collectors.toSet());
    }

    @Test
    void everyWrapperPassesOnWhatTheAdapterInItIs() {
        List<JavaClass> wrappers = adapters().stream().filter(WrappedAdaptersTest::wrapsAnother)
                .filter(wrapper -> !NEVER_AROUND_A_LATE_ONE.contains(wrapper.getName())).toList();

        assertThat(wrappers).extracting(JavaClass::getSimpleName).contains("AddressCheckedProviderAdapter", "Watched", "RecordingAdapter");
        assertThat(capabilitiesTheRouterKnows()).extracting(JavaClass::getSimpleName).contains("BuiltByItsFirstCall");
        assertThat(wrappers).allSatisfy(wrapper ->
                assertThat(wrapper.getAllRawInterfaces()).as(wrapper.getName()).containsAll(capabilitiesTheRouterKnows()));
    }
}
