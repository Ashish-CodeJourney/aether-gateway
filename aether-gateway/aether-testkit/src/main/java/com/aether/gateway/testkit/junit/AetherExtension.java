package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The JUnit Jupiter extension behind {@link AetherTest}. It keeps one
 * gateway per test in that test's own {@link ExtensionContext} store, so
 * it holds no state itself and tests running in parallel never meet.
 */
public final class AetherExtension implements BeforeEachCallback, AfterEachCallback, ParameterResolver {

    private static final Namespace NAMESPACE = Namespace.create(AetherExtension.class);
    private static final String GATEWAY = "gateway";
    private static final List<String> DEFAULT_PROVIDERS = List.of("primary", "fallback");

    private record Settings(List<String> providers, int maxRetriesPerProvider) {
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        List<Object> instances = context.getRequiredTestInstances().getAllInstances();
        boolean injectsFields = instances.stream().anyMatch(instance -> !injectableFields(instance.getClass()).isEmpty());
        if (!injectsFields) {
            return;
        }
        if (context.getTestInstanceLifecycle().filter(TestInstance.Lifecycle.PER_CLASS::equals).isPresent()) {
            throw new ExtensionConfigurationException(
                    "@AetherTest cannot inject fields when the test class uses @TestInstance(PER_CLASS): "
                            + "tests would share the fields while each has its own gateway. "
                            + "Take AetherTestGateway and @AetherMock MockLlm as method parameters instead.");
        }
        AetherTestGateway gateway = gatewayOf(context);
        instances.forEach(instance -> injectableFields(instance.getClass()).forEach(field -> inject(field, instance, gateway, context)));
    }

    @Override
    public void afterEach(ExtensionContext context) {
        AetherTestGateway gateway = context.getStore(NAMESPACE).remove(GATEWAY, AetherTestGateway.class);
        if (gateway == null) {
            return;
        }
        gateway.close();
        List<UnmatchedRequestError> unmatched = gateway.unmatchedRequests();
        if (!unmatched.isEmpty() && context.getExecutionException().isEmpty()) {
            AssertionError failure = new AssertionError(
                    "A MockLlm received a request that no scripted rule matches, and the test did not fail on it. "
                            + "Was the error caught?\n\n" + unmatched.get(0).getMessage(), unmatched.get(0));
            unmatched.stream().skip(1).forEach(failure::addSuppressed);
            throw failure;
        }
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        Class<?> type = parameterContext.getParameter().getType();
        return type == AetherTestGateway.class || type == MockLlm.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        if (parameterContext.getDeclaringExecutable() instanceof Constructor || extensionContext.getTestMethod().isEmpty()) {
            throw new ParameterResolutionException(
                    "@AetherTest state belongs to one test: take AetherTestGateway and @AetherMock MockLlm as parameters of a test, "
                            + "@BeforeEach or @AfterEach method, or as instance fields, not in a constructor or a @BeforeAll/@AfterAll method.");
        }
        AetherTestGateway gateway = gatewayOf(extensionContext);
        if (parameterContext.getParameter().getType() == AetherTestGateway.class) {
            return gateway;
        }
        String provider = parameterContext.findAnnotation(AetherMock.class)
                .map(AetherMock::value)
                .orElseThrow(() -> new ParameterResolutionException(
                        "A MockLlm parameter needs @AetherMock(\"provider-name\") to say which provider it is. "
                                + "Declared providers: " + settingsOf(extensionContext).providers() + "."));
        return mockOf(gateway, provider, extensionContext);
    }

    private static AetherTestGateway gatewayOf(ExtensionContext context) {
        ExtensionContext.Store store = context.getStore(NAMESPACE);
        AetherTestGateway existing = store.get(GATEWAY, AetherTestGateway.class);
        if (existing != null) {
            return existing;
        }
        Settings settings = settingsOf(context);
        AetherTestGateway created = AetherTestGateway.builder()
                .providers(settings.providers().stream().map(MockLlm::named).toArray(MockLlm[]::new))
                .maxRetriesPerProvider(settings.maxRetriesPerProvider())
                .build();
        store.put(GATEWAY, created);
        return created;
    }

    private static MockLlm mockOf(AetherTestGateway gateway, String provider, ExtensionContext context) {
        List<String> declared = settingsOf(context).providers();
        if (!declared.contains(provider)) {
            throw new ParameterResolutionException(
                    "@AetherMock(\"" + provider + "\") names a provider this test's gateway does not have. "
                            + "Declared providers: " + declared + ". Add it with @AetherTest(providers = {...}).");
        }
        return gateway.mock(provider);
    }

    private static Settings settingsOf(ExtensionContext context) {
        Optional<AetherTest> onMethod = context.getTestMethod().flatMap(method -> AnnotationSupport.findAnnotation(method, AetherTest.class));
        Optional<AetherTest> annotation = onMethod.or(() -> Stream
                .<Class<?>>iterate(context.getRequiredTestClass(), type -> type != null, type -> type.getEnclosingClass())
                .map(type -> AnnotationSupport.findAnnotation(type, AetherTest.class))
                .flatMap(Optional::stream)
                .findFirst());
        return annotation
                .map(settings -> new Settings(List.of(settings.providers()), settings.maxRetriesPerProvider()))
                .orElse(new Settings(DEFAULT_PROVIDERS, 0));
    }

    private static List<Field> injectableFields(Class<?> testClass) {
        return ReflectionSupport.findFields(
                testClass,
                field -> field.getType() == AetherTestGateway.class && !Modifier.isStatic(field.getModifiers())
                        || field.isAnnotationPresent(AetherMock.class),
                HierarchyTraversalMode.TOP_DOWN);
    }

    private static void inject(Field field, Object instance, AetherTestGateway gateway, ExtensionContext context) {
        boolean forMock = field.isAnnotationPresent(AetherMock.class);
        if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())
                || (forMock && field.getType() != MockLlm.class)) {
            throw new ExtensionConfigurationException(forMock
                    ? "@AetherMock field " + field.getName() + " must be a non-static, non-final MockLlm"
                    : "AetherTestGateway field " + field.getName() + " must not be final to be injected by @AetherTest");
        }
        Object value = forMock ? mockOf(gateway, field.getAnnotation(AetherMock.class).value(), context) : gateway;
        try {
            field.setAccessible(true);
            field.set(instance, value);
        } catch (IllegalAccessException | RuntimeException inaccessible) {
            throw new ExtensionConfigurationException("@AetherTest could not set field " + field.getName(), inaccessible);
        }
    }
}
