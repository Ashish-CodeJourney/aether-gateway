package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.hierarchical.ExclusiveResource;
import org.junit.platform.engine.support.hierarchical.Node;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lock is on the class, not on its methods. JUnit may start a class
 * without a lock on a thread that waits inside another locked test, and
 * then fails the class because it cannot run the locked method there.
 */
class SharedContextLocksTest {

    @Fixture
    static class NotASliceItself {

        @Nested
        @SpringBootTest(classes = SupportApplication.class)
        @AetherSpringTest
        class One {
            @Test
            void test() {
            }

            @Nested
            class InsideIt {
                @Test
                void test() {
                }
            }
        }

        @Nested
        @SpringBootTest(classes = SupportApplication.class)
        @AetherSpringTest
        class OnTheSameContext {
            @Test
            void test() {
            }
        }

        @Nested
        @SpringBootTest(classes = SupportApplication.class, properties = "fixture=another-context")
        @AetherSpringTest
        class OnAnotherContext {
            @Test
            void test() {
            }
        }
    }

    private static Set<String> locksOf(Class<?> enclosing, Class<?> nested) {
        TestDescriptor engine = EngineTestKit.engine("junit-jupiter")
                .selectors(DiscoverySelectors.selectNestedClass(List.of(enclosing), nested)).discover().getEngineDescriptor();
        return engine.getDescendants().stream()
                .filter(descriptor -> descriptor.getUniqueId().getLastSegment().getValue().equals(nested.getSimpleName()))
                .flatMap(descriptor -> ((Node<?>) descriptor).getExclusiveResources().stream())
                .map(ExclusiveResource::getKey)
                .collect(Collectors.toSet());
    }

    @Test
    void aNestedClassHoldsTheLockOfItsContextItself() {
        Set<String> one = locksOf(NotASliceItself.class, NotASliceItself.One.class);

        assertThat(one).hasSize(1);
        assertThat(locksOf(NotASliceItself.class, NotASliceItself.OnTheSameContext.class)).isEqualTo(one);
        assertThat(locksOf(NotASliceItself.class, NotASliceItself.OnAnotherContext.class)).hasSize(1).isNotEqualTo(one);
    }
}
