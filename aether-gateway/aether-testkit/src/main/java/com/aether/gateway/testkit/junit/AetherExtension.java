package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.VirtualClock;
import com.aether.gateway.testkit.cassette.CassetteMismatchError;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.cassette.CassetteStore;
import com.aether.gateway.testkit.cassette.MatchRules;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import com.aether.gateway.testkit.cassette.Redaction;
import org.junit.jupiter.api.TestInstance;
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
import org.junit.platform.commons.annotation.Testable;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The JUnit Jupiter extension behind {@link AetherTest} and
 * {@link AetherReplay}. It keeps one gateway, and one cassette session
 * when the test replays, per test in that test's own
 * {@link ExtensionContext} store, so it holds no state itself and tests
 * running in parallel never meet.
 */
public final class AetherExtension implements BeforeEachCallback, AfterEachCallback, ParameterResolver,
        TestExecutionExceptionHandler, LifecycleMethodExecutionExceptionHandler {

    private static final Namespace NAMESPACE = Namespace.create(AetherExtension.class);
    private static final String GATEWAY = "gateway";
    private static final String SESSION = "cassette-session";
    private static final String DEFAULT_CASSETTE_DIRECTORY = "src/test/resources/aether-cassettes";
    private static final String REPORT_KEY = "aether-testkit";
    private static final Pattern TEMPLATE_INVOCATION = Pattern.compile("-invocation:#(\\d+)]");
    private static final List<String> DEFAULT_PROVIDERS = List.of("primary", "fallback");

    private record Settings(List<String> providers, int maxRetriesPerProvider) {
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        if (find(context, AetherReplay.class).isPresent()) {
            gatewayOf(context);
        }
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
        Optional<CassetteSession> session = Optional.ofNullable(context.getStore(NAMESPACE).remove(SESSION, CassetteSession.class));
        if (gateway == null) {
            session.ifPresent(CassetteSession::discard);
            return;
        }
        gateway.close();
        boolean failed = context.getExecutionException().isPresent();
        Optional<AssertionError> swallowed = failed
                ? Optional.empty()
                : gateway.unmatchedRequestFailure().or(() -> session.flatMap(AetherExtension::swallowedMismatch));
        if (failed || swallowed.isPresent()) {
            session.ifPresent(CassetteSession::discard);
        }
        if (swallowed.isPresent()) {
            throw swallowed.get();
        }
        session.ifPresent(open -> {
            open.close();
            if (open.recording()) {
                context.publishReportEntry(REPORT_KEY, "Recorded cassette \"" + open.name() + "\" to " + open.location());
            }
        });
    }

    /** A recording run has real keys, and what a provider says about one must not reach a report. */
    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable failure) throws Throwable {
        throw asItMayBeShown(context, failure);
    }

    @Override
    public void handleBeforeEachMethodExecutionException(ExtensionContext context, Throwable failure) throws Throwable {
        throw asItMayBeShown(context, failure);
    }

    @Override
    public void handleAfterEachMethodExecutionException(ExtensionContext context, Throwable failure) throws Throwable {
        throw asItMayBeShown(context, failure);
    }

    private static Throwable asItMayBeShown(ExtensionContext context, Throwable failure) {
        return Optional.ofNullable(context.getStore(NAMESPACE).get(SESSION, CassetteSession.class))
                .filter(CassetteSession::recording)
                .map(session -> session.withoutSecrets(failure))
                .orElse(failure);
    }

    private static Optional<AssertionError> swallowedMismatch(CassetteSession session) {
        List<CassetteMismatchError> mismatches = session.mismatches();
        if (mismatches.isEmpty()) {
            return Optional.empty();
        }
        AssertionError failure = new AssertionError(
                "A request matched no recording in the cassette, and the test did not fail on it. "
                        + "Was the error caught?\n\n" + mismatches.get(0).getMessage(), mismatches.get(0));
        mismatches.stream().skip(1).forEach(failure::addSuppressed);
        return Optional.of(failure);
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        Class<?> type = parameterContext.getParameter().getType();
        return type == AetherTestGateway.class || type == MockLlm.class || type == CassetteSession.class;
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
        if (parameterContext.getParameter().getType() == CassetteSession.class) {
            return Optional.ofNullable(extensionContext.getStore(NAMESPACE).get(SESSION, CassetteSession.class))
                    .orElseThrow(() -> new ParameterResolutionException(
                            "A CassetteSession parameter needs @AetherReplay on the test method or its class."));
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
        VirtualClock clock = new VirtualClock();
        ProviderAdapter[] providers = find(context, AetherReplay.class)
                .map(replay -> cassetteProviders(replay, settings, clock, context))
                .orElseGet(() -> settings.providers().stream().map(MockLlm::named).toArray(ProviderAdapter[]::new));
        AetherTestGateway.Builder builder = AetherTestGateway.builder()
                .clock(clock)
                .providers(providers)
                .maxRetriesPerProvider(settings.maxRetriesPerProvider());
        configure(builder, context);
        AetherTestGateway created = builder.build();
        if (created.clock() != clock && find(context, AetherReplay.class).isPresent()) {
            throw new ExtensionConfigurationException("@AetherConfigure cannot set the clock of a test with @AetherReplay: "
                    + "its cassette's timings run on the gateway's own clock.");
        }
        store.put(GATEWAY, created);
        return created;
    }

    private static void configure(AetherTestGateway.Builder builder, ExtensionContext context) {
        context.getRequiredTestInstances().getAllInstances().forEach(instance ->
                AnnotationSupport.findAnnotatedMethods(instance.getClass(), AetherConfigure.class, HierarchyTraversalMode.TOP_DOWN)
                        .forEach(method -> ReflectionSupport.invokeMethod(requireConfigures(method), instance, builder)));
    }

    private static Method requireConfigures(Method method) {
        if (method.getReturnType() != void.class || !List.of(method.getParameterTypes()).equals(List.of(AetherTestGateway.Builder.class))) {
            throw new ExtensionConfigurationException("@AetherConfigure method " + method.getName()
                    + " must take one AetherTestGateway.Builder and return nothing: @AetherConfigure void "
                    + method.getName() + "(AetherTestGateway.Builder gateway)");
        }
        return method;
    }

    private static ProviderAdapter[] cassetteProviders(AetherReplay replay, Settings settings, VirtualClock clock, ExtensionContext context) {
        RecordingEnvironment environment = RecordingEnvironment.of(key -> context.getConfigurationParameter(key).orElse(null), System::getenv);
        CassetteMode mode = environment.mode(replay.mode());
        Path directory = replay.dir().isEmpty()
                ? environment.cassetteDirectory().orElse(Path.of(DEFAULT_CASSETTE_DIRECTORY))
                : Path.of(replay.dir());
        CassetteStore store = CassetteStore.directory(directory);
        String name = cassetteName(context);
        boolean records = mode == CassetteMode.RECORD || (mode == CassetteMode.RECORD_MISSING && store.read(name).isEmpty());
        Optional<LiveProviders> live = records && replay.live() != LiveProviders.None.class
                ? Optional.of(ReflectionSupport.newInstance(replay.live()))
                : Optional.empty();
        MatchRules rules = MatchRules.defaults().ignoring(replay.ignore());
        CassetteSession.Builder builder = CassetteSession.builder()
                .store(store)
                .name(name)
                .mode(mode)
                .matching(replay.matchProvider() ? rules.matchingProvider() : rules)
                .redaction(Redaction.defaults()
                        .excludeFields(replay.excludeFields())
                        .secrets(live.map(providers -> providers.secrets().toArray(String[]::new)).orElse(new String[0])))
                .environment(environment)
                .answeringAsReplayed();
        CassetteSession session = (replay.timings() ? builder.recordTimings().replayTimings(clock) : builder).open();
        context.getStore(NAMESPACE).put(SESSION, session);
        if (!session.recording()) {
            return settings.providers().stream().map(session::provider).toArray(ProviderAdapter[]::new);
        }
        LiveProviders real = live.orElseThrow(() -> new ExtensionConfigurationException(
                "Recording cassette \"" + session.name() + "\" needs the real providers. Set @AetherReplay(live = ...) to a class with a public "
                        + "no-argument constructor that implements LiveProviders and creates the adapter for each of " + settings.providers() + "."));
        return settings.providers().stream()
                .map(provider -> session.provider(liveAdapter(real, provider)))
                .toArray(ProviderAdapter[]::new);
    }

    private static ProviderAdapter liveAdapter(LiveProviders live, String provider) {
        ProviderAdapter adapter = live.create(provider);
        if (adapter == null || !provider.equals(adapter.providerName())) {
            throw new ExtensionConfigurationException(live.getClass().getSimpleName() + ".create(\"" + provider + "\") returned "
                    + (adapter == null ? "null" : "an adapter named \"" + adapter.providerName() + "\"")
                    + "; it must return the adapter for the provider it was asked for.");
        }
        return adapter;
    }

    /**
     * A method's own {@code cassette} names its cassette. Otherwise the
     * cassette is {@code <directory>/<method>}, the directory being the
     * class's {@code cassette} or the test class's name. Each invocation
     * of a repeated or parameterized test, or of a parameterized class,
     * adds its number, so no two invocations share a cassette.
     */
    private static String cassetteName(ExtensionContext context) {
        Method method = context.getRequiredTestMethod();
        return ownCassetteOf(method).orElseGet(() -> sharedCassetteName(context, method))
                + TEMPLATE_INVOCATION.matcher(context.getUniqueId()).results().map(invocation -> "-" + invocation.group(1)).collect(Collectors.joining());
    }

    private static String sharedCassetteName(ExtensionContext context, Method method) {
        Class<?> testClass = context.getRequiredTestClass();
        String className = testClass.getName().substring(testClass.getPackageName().isEmpty() ? 0 : testClass.getPackageName().length() + 1)
                .replace('$', '.');
        String shared = findOnClass(context, AetherReplay.class).map(AetherReplay::cassette).filter(name -> !name.isEmpty()).orElse(className)
                + "/" + method.getName();
        long sameName = ReflectionSupport.findMethods(testClass,
                        other -> other.getName().equals(method.getName()) && AnnotationSupport.isAnnotated(other, Testable.class)
                                && ownCassetteOf(other).isEmpty(),
                        HierarchyTraversalMode.TOP_DOWN)
                .size();
        if (sameName > 1) {
            throw new ExtensionConfigurationException(className + " has " + sameName + " test methods named \"" + method.getName()
                    + "\", and they would share the cassette \"" + shared + "\". Name a cassette for each: @AetherReplay(cassette = \"...\") on the method.");
        }
        return shared;
    }

    private static Optional<String> ownCassetteOf(Method method) {
        return AnnotationSupport.findAnnotation(method, AetherReplay.class).map(AetherReplay::cassette).filter(name -> !name.isEmpty());
    }

    private static MockLlm mockOf(AetherTestGateway gateway, String provider, ExtensionContext context) {
        if (find(context, AetherReplay.class).isPresent()) {
            throw new ParameterResolutionException("@AetherMock(\"" + provider + "\") cannot be used with @AetherReplay: "
                    + "this test's providers answer from a cassette, so there is no MockLlm to script.");
        }
        try {
            return gateway.mock(provider);
        } catch (IllegalArgumentException unknown) {
            throw new ParameterResolutionException(
                    "@AetherMock(\"" + provider + "\") names no mock provider of this test's gateway. "
                            + unknown.getMessage() + ". Add it with @AetherTest(providers = {...}) or in an @AetherConfigure method.", unknown);
        }
    }

    private static Settings settingsOf(ExtensionContext context) {
        return find(context, AetherTest.class)
                .map(settings -> new Settings(List.of(settings.providers()), settings.maxRetriesPerProvider()))
                .orElse(new Settings(DEFAULT_PROVIDERS, 0));
    }

    /** The annotation on the test method, or else on the test class or the nearest class enclosing it. */
    private static <A extends Annotation> Optional<A> find(ExtensionContext context, Class<A> annotation) {
        return context.getTestMethod()
                .flatMap(method -> AnnotationSupport.findAnnotation(method, annotation))
                .or(() -> findOnClass(context, annotation));
    }

    private static <A extends Annotation> Optional<A> findOnClass(ExtensionContext context, Class<A> annotation) {
        return Stream.<Class<?>>iterate(context.getRequiredTestClass(), type -> type != null, type -> type.getEnclosingClass())
                .map(type -> AnnotationSupport.findAnnotation(type, annotation))
                .flatMap(Optional::stream)
                .findFirst();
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
