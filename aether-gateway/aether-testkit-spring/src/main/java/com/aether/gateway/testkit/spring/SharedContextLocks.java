package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.parallel.ResourceLocksProvider;
import org.springframework.test.context.BootstrapUtils;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

/**
 * Tells JUnit which tests may not run at the same time: those on the same
 * application context, whose beans they share. JUnit then schedules them
 * one after the other, and no thread waits inside a test. The key is the
 * hash of the configuration Spring caches the context by, so two contexts
 * share one only by a coincidence that costs time and nothing else.
 */
final class SharedContextLocks implements ResourceLocksProvider {

    @Override
    public Set<Lock> provideForMethod(List<Class<?>> enclosingInstanceTypes, Class<?> testClass, Method testMethod) {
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
