package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.TestContextAnnotationUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Spring asks this for every test class. A class with none of this
 * module's annotations gets nothing, so its context is untouched.
 */
final class AetherContextCustomizerFactory implements ContextCustomizerFactory {

    private static final String STARTER = "com.aether.gateway.starter.AetherRouter";
    private static final String SPRING_AI = "org.springframework.ai.chat.model.ChatModel";

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass, List<ContextConfigurationAttributes> configAttributes) {
        boolean slice = TestContextAnnotationUtils.hasAnnotation(testClass, AetherSpringTest.class);
        boolean springAi = TestContextAnnotationUtils.hasAnnotation(testClass, SpringAiCassettes.class);
        if (slice && springAi) {
            throw new IllegalStateException(testClass.getSimpleName() + " has both @AetherSpringTest and @SpringAiCassettes. "
                    + "Use @AetherSpringTest, with @AetherCassette to replay recordings, when the application calls models through Aether's starter, "
                    + "and @SpringAiCassettes when it does not.");
        }
        if (slice) {
            require(STARTER, "@AetherSpringTest", "aether-spring-boot-starter",
                    "For a Spring AI application without it, use @SpringAiCassettes.");
            return new GatewaySliceCustomizer(!mayRecord(testClass)
                    && !TestContextAnnotationUtils.findMergedAnnotation(testClass, AetherSpringTest.class).allowOwnSpringAiModels());
        }
        if (springAi) {
            require(SPRING_AI, "@SpringAiCassettes", "Spring AI (spring-ai-model)",
                    "For an application on Aether's starter, use @AetherSpringTest.");
            return new ChatModelCassettesCustomizer(!mayRecord(testClass));
        }
        return null;
    }

    private static void require(String type, String annotation, String library, String otherwise) {
        if (!ClassUtils.isPresent(type, AetherContextCustomizerFactory.class.getClassLoader())) {
            throw new IllegalStateException(annotation + " needs " + library + ", which is not on the test classpath. " + otherwise);
        }
    }

    private static boolean mayRecord(Class<?> testClass) {
        RecordingEnvironment environment = RecordingEnvironment.system();
        Stream<AetherCassette> onMethods = Arrays.stream(ReflectionUtils.getAllDeclaredMethods(testClass))
                .map(method -> AnnotatedElementUtils.findMergedAnnotation(method, AetherCassette.class));
        AetherCassette onClass = TestContextAnnotationUtils.findMergedAnnotation(testClass, AetherCassette.class);
        return environment.mode(CassetteMode.REPLAY) != CassetteMode.REPLAY
                || Stream.concat(Stream.ofNullable(onClass), onMethods)
                        .filter(Objects::nonNull)
                        .anyMatch(cassette -> environment.mode(cassette.mode()) != CassetteMode.REPLAY);
    }
}
