package com.aether.gateway.testkit.spring;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.util.ClassUtils;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Stops a context with a Spring AI model that calls its provider past the
 * router: a test on mocks would reach the network without a sign. Spring
 * AI may not be there, so its types are known by name.
 */
final class OwnSpringAiModels implements SmartInitializingSingleton {

    private static final List<String> MODELS = List.of("org.springframework.ai.chat.model.ChatModel", "org.springframework.ai.embedding.EmbeddingModel");
    private static final String OF_AETHER = "com.aether.gateway.springai.";

    private final ConfigurableListableBeanFactory beans;

    OwnSpringAiModels(ConfigurableListableBeanFactory beans) {
        this.beans = beans;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String own = MODELS.stream().flatMap(this::beansOf).distinct()
                .filter(name -> !classOf(name).startsWith(OF_AETHER))
                .map(name -> name + " (" + classOf(name) + ")")
                .collect(Collectors.joining(", "));
        if (!own.isEmpty()) {
            throw new IllegalStateException("The application has Spring AI models that do not go through Aether, so @AetherSpringTest cannot answer for them "
                    + "and calling one would reach its provider: " + own + ".\n"
                    + "- To leave them out of the test, set the property spring.ai.model.chat=none or spring.ai.model.embedding=none, or replace the bean.\n"
                    + "- If the test mocks them, or they call Aether themselves, say so: @AetherSpringTest(allowOwnSpringAiModels = true).\n"
                    + "- An application whose models do not go through Aether is tested with @SpringAiCassettes instead.");
        }
    }

    private Stream<String> beansOf(String model) {
        ClassLoader loader = beans.getBeanClassLoader();
        return ClassUtils.isPresent(model, loader)
                ? Stream.of(beans.getBeanNamesForType(ClassUtils.resolveClassName(model, loader), true, false))
                : Stream.empty();
    }

    private String classOf(String name) {
        Class<?> type = beans.containsSingleton(name) ? AopUtils.getTargetClass(beans.getBean(name)) : beans.getType(name);
        return type == null ? "unknown" : ClassUtils.getUserClass(type).getName();
    }
}
