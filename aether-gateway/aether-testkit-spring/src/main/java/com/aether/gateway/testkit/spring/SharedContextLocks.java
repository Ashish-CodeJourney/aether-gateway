package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.parallel.ResourceLocksProvider;
import org.springframework.test.context.BootstrapUtils;

import java.util.List;
import java.util.Set;

/**
 * Tells JUnit which tests may not run at the same time: those on the same
 * application context, whose beans they share. JUnit then schedules them
 * one after the other, and no thread waits inside a test.
 *
 * <p>The lock is on the class. On the methods alone, JUnit could start the
 * class on a thread that waits inside another locked test, where it can
 * then neither run nor postpone the method. The key is the
 * hash of the configuration Spring caches the context by, so two contexts
 * share one only by a coincidence that costs time and nothing else.
 */
final class SharedContextLocks implements ResourceLocksProvider {

    @Override
    public Set<Lock> provideForClass(Class<?> testClass) {
        return lockOf(testClass);
    }

    @Override
    public Set<Lock> provideForNestedClass(List<Class<?>> enclosingInstanceTypes, Class<?> testClass) {
        return lockOf(testClass);
    }

    private static Set<Lock> lockOf(Class<?> testClass) {
        return Set.of(new Lock("aether-testkit-spring:" + contextOf(testClass)));
    }

    private static String contextOf(Class<?> testClass) {
        try {
            return Integer.toHexString(BootstrapUtils.resolveTestContextBootstrapper(testClass).buildMergedContextConfiguration().hashCode());
        } catch (RuntimeException brokenConfiguration) {
            // Spring reports it, with the reason, when the class runs.
            return testClass.getName();
        }
    }
}
