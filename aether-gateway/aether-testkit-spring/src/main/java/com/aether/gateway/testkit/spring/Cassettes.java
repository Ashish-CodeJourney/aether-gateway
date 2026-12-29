package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.cassette.CassetteStore;
import com.aether.gateway.testkit.cassette.MatchRules;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import com.aether.gateway.testkit.cassette.Redaction;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.annotation.Testable;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;
import org.springframework.test.context.TestContextAnnotationUtils;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Which cassette a test uses, and how it is opened. The names are those {@code @AetherReplay} gives. */
@AetherCassette
final class Cassettes {

    private static final String DEFAULT_DIRECTORY = "src/test/resources/aether-cassettes";
    private static final Pattern INVOCATION = Pattern.compile("-invocation:#(\\d+)]");
    private static final AetherCassette DEFAULTS = Cassettes.class.getAnnotation(AetherCassette.class);

    private Cassettes() {
    }

    static Optional<AetherCassette> settingsOf(ExtensionContext test) {
        return AnnotationSupport.findAnnotation(test.getRequiredTestMethod(), AetherCassette.class).or(() -> onClass(test));
    }

    static CassetteSession open(ExtensionContext test, Secrets secrets) {
        AetherCassette settings = settingsOf(test).orElse(DEFAULTS);
        RecordingEnvironment environment = RecordingEnvironment.of(key -> test.getConfigurationParameter(key).orElse(null), System::getenv);
        Path directory = settings.dir().isEmpty()
                ? environment.cassetteDirectory().orElse(Path.of(DEFAULT_DIRECTORY))
                : Path.of(settings.dir());
        MatchRules rules = MatchRules.defaults().ignoring(settings.ignore());
        CassetteStore store = CassetteStore.directory(directory);
        String name = nameFor(test);
        CassetteMode mode = environment.mode(settings.mode());
        boolean records = mode == CassetteMode.RECORD || mode == CassetteMode.RECORD_MISSING && store.read(name).isEmpty();
        Redaction masking = (settings.maskPersonalData() ? Redaction.defaults() : Redaction.defaults().withoutPii()).excludeFields(settings.excludeFields());
        return CassetteSession.builder()
                .store(store)
                .name(name)
                .mode(mode)
                .matching(settings.matchProvider() ? rules.matchingProvider() : rules)
                .redaction(secrets.chosenBy(settings, records).addedTo(masking))
                .environment(environment)
                .answeringAsReplayed()
                .open();
    }

    private static Optional<AetherCassette> onClass(ExtensionContext test) {
        return Optional.ofNullable(TestContextAnnotationUtils.findMergedAnnotation(test.getRequiredTestClass(), AetherCassette.class));
    }

    private static String nameFor(ExtensionContext test) {
        Method method = test.getRequiredTestMethod();
        return ownNameOf(method).orElseGet(() -> sharedNameFor(test, method))
                + INVOCATION.matcher(test.getUniqueId()).results().map(invocation -> "-" + invocation.group(1)).collect(Collectors.joining());
    }

    private static String sharedNameFor(ExtensionContext test, Method method) {
        Class<?> testClass = test.getRequiredTestClass();
        String className = testClass.getName().substring(testClass.getPackageName().isEmpty() ? 0 : testClass.getPackageName().length() + 1)
                .replace('$', '.');
        String shared = onClass(test).map(AetherCassette::value).filter(name -> !name.isEmpty()).orElse(className) + "/" + method.getName();
        long sameName = ReflectionSupport.findMethods(testClass,
                other -> other.getName().equals(method.getName()) && AnnotationSupport.isAnnotated(other, Testable.class) && ownNameOf(other).isEmpty(),
                HierarchyTraversalMode.TOP_DOWN).size();
        if (sameName > 1) {
            throw new ExtensionConfigurationException(className + " has " + sameName + " test methods named \"" + method.getName()
                    + "\", and they would share the cassette \"" + shared + "\". Name a cassette for each: @AetherCassette(\"...\") on the method.");
        }
        return shared;
    }

    private static Optional<String> ownNameOf(Method method) {
        return AnnotationSupport.findAnnotation(method, AetherCassette.class).map(AetherCassette::value).filter(name -> !name.isEmpty());
    }
}
