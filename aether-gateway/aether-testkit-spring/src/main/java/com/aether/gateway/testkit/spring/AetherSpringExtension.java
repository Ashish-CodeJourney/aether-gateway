package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.junit.AetherMock;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.LifecycleMethodExecutionExceptionHandler;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Gives each test its own gateway or cassette on the shared application
 * context, and takes it back afterwards. What belongs to a test is kept
 * in that test's {@link ExtensionContext} store.
 */
final class AetherSpringExtension implements BeforeEachCallback, AfterEachCallback, ParameterResolver,
        TestExecutionExceptionHandler, LifecycleMethodExecutionExceptionHandler {

    private static final Namespace NAMESPACE = Namespace.create(AetherSpringExtension.class);
    private static final String REPORT_KEY = "aether-testkit";
    private static final Set<Class<?>> INJECTABLE = Set.of(AetherTestGateway.class, MockLlm.class, VirtualClock.class, CassetteSession.class);

    @Override
    public void beforeEach(ExtensionContext test) {
        TestSlice slice = sliceOf(test);
        Optional<Function<List<String>, CassetteSession>> cassette = slice.alwaysOnCassettes() || Cassettes.settingsOf(test).isPresent()
                ? Optional.of(secrets -> Cassettes.open(test, secrets))
                : Optional.empty();
        test.getStore(NAMESPACE).put(TestSlice.Running.class, slice.begin(cassette));
        test.getRequiredTestInstances().getAllInstances()
                .forEach(instance -> injectableFields(instance.getClass()).forEach(field -> inject(field, instance, test)));
    }

    private static TestSlice sliceOf(ExtensionContext test) {
        try {
            return SpringExtension.getApplicationContext(test).getBean(TestSlice.class);
        } catch (NoSuchBeanDefinitionException notCustomized) {
            throw new ExtensionConfigurationException("The application context of " + test.getRequiredTestClass().getSimpleName()
                    + " was not prepared by @AetherSpringTest or @SpringAiCassettes. Put the annotation on the class that configures the context, "
                    + "beside @SpringBootTest.", notCustomized);
        }
    }

    @Override
    public void afterEach(ExtensionContext test) {
        TestSlice.Running running = test.getStore(NAMESPACE).remove(TestSlice.Running.class, TestSlice.Running.class);
        if (running == null) {
            return;
        }
        running.end();
        Optional<CassetteSession> cassette = running.cassette();
        if (test.getExecutionException().isPresent()) {
            cassette.ifPresent(CassetteSession::discard);
            return;
        }
        Optional<AssertionError> swallowed = running.swallowed().or(() -> cassette.flatMap(session -> Swallowed.mismatch(session.mismatches())));
        if (swallowed.isPresent()) {
            cassette.ifPresent(CassetteSession::discard);
            throw (AssertionError) running.asItMayBeShown(swallowed.get());
        }
        cassette.ifPresent(session -> {
            session.close();
            if (session.recording()) {
                test.publishReportEntry(REPORT_KEY, "Recorded cassette \"" + session.name() + "\" to " + session.location());
            }
        });
    }

    @Override
    public void handleTestExecutionException(ExtensionContext test, Throwable failure) throws Throwable {
        throw asItMayBeShown(test, failure);
    }

    @Override
    public void handleBeforeEachMethodExecutionException(ExtensionContext test, Throwable failure) throws Throwable {
        throw asItMayBeShown(test, failure);
    }

    @Override
    public void handleAfterEachMethodExecutionException(ExtensionContext test, Throwable failure) throws Throwable {
        throw asItMayBeShown(test, failure);
    }

    private static Throwable asItMayBeShown(ExtensionContext test, Throwable failure) {
        TestSlice.Running running = test.getStore(NAMESPACE).get(TestSlice.Running.class, TestSlice.Running.class);
        return running == null ? failure : running.asItMayBeShown(failure);
    }

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        return INJECTABLE.contains(parameter.getParameter().getType());
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        TestSlice.Running running = parameter.getDeclaringExecutable() instanceof Constructor
                ? null
                : context.getStore(NAMESPACE).get(TestSlice.Running.class, TestSlice.Running.class);
        if (running == null) {
            throw new ParameterResolutionException(parameter.getParameter().getType().getSimpleName() + " belongs to one test: take it as a "
                    + "parameter of a test, @BeforeEach or @AfterEach method, not of a constructor or a @BeforeAll/@AfterAll method.");
        }
        Class<?> type = parameter.getParameter().getType();
        if (type == CassetteSession.class) {
            return running.cassette().orElseThrow(() -> new ParameterResolutionException(
                    "A CassetteSession parameter needs @AetherCassette on the test method or its class."));
        }
        AetherTestGateway gateway = running.gateway().orElseThrow(() -> new ParameterResolutionException("With @SpringAiCassettes there is no "
                + type.getSimpleName() + ": the application's chat models answer from a cassette, not through Aether's router. Take a CassetteSession."));
        if (type == AetherTestGateway.class) {
            return gateway;
        }
        if (type == VirtualClock.class) {
            return gateway.clock();
        }
        return mock(running, gateway, parameter.findAnnotation(AetherMock.class).orElseThrow(() -> new ParameterResolutionException(
                "A MockLlm parameter needs @AetherMock(\"provider-name\") to say which provider of the routing file it is.")));
    }

    private static MockLlm mock(TestSlice.Running running, AetherTestGateway gateway, AetherMock named) {
        if (running.cassette().isPresent()) {
            throw new ParameterResolutionException("@AetherMock(\"" + named.value() + "\") cannot be used with @AetherCassette: "
                    + "this test's providers answer from a cassette, so there is no MockLlm to script.");
        }
        try {
            return gateway.mock(named.value());
        } catch (IllegalArgumentException unknown) {
            throw new ParameterResolutionException("@AetherMock(\"" + named.value() + "\") names a provider the application's routing file does not have. "
                    + unknown.getMessage(), unknown);
        }
    }

    private static List<Field> injectableFields(Class<?> testClass) {
        return ReflectionSupport.findFields(testClass,
                field -> field.isAnnotationPresent(AetherMock.class)
                        || (field.getType() == AetherTestGateway.class && !Modifier.isStatic(field.getModifiers())),
                HierarchyTraversalMode.TOP_DOWN);
    }

    private static void inject(Field field, Object instance, ExtensionContext test) {
        AetherMock named = field.getAnnotation(AetherMock.class);
        if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers()) || (named != null && field.getType() != MockLlm.class)) {
            throw new ExtensionConfigurationException(named == null
                    ? "AetherTestGateway field " + field.getName() + " must not be final"
                    : "@AetherMock field " + field.getName() + " must be a non-static, non-final MockLlm");
        }
        TestSlice.Running running = test.getStore(NAMESPACE).get(TestSlice.Running.class, TestSlice.Running.class);
        AetherTestGateway gateway = running.gateway().orElseThrow(() -> new ExtensionConfigurationException("Field " + field.getName()
                + " cannot be set with @SpringAiCassettes: the application's chat models answer from a cassette, not through Aether's router."));
        try {
            field.setAccessible(true);
            field.set(instance, named == null ? gateway : mock(running, gateway, named));
        } catch (IllegalAccessException inaccessible) {
            throw new ExtensionConfigurationException("Field " + field.getName() + " could not be set", inaccessible);
        }
    }
}
