package com.aether.gateway.testkit.spring;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Puts a cassette in front of every chat model bean. Two test classes
 * with this customizer can share a context unless one may record and the
 * other only replays: then only one of them must have the real keys.
 */
record ChatModelCassettesCustomizer(boolean onlyReplays) implements ContextCustomizer {

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
        if (onlyReplays) {
            context.getEnvironment().getPropertySources().addFirst(StandInApiKeys.forModelsOn(context.getClassLoader()));
        }
        ChatModelCassettes cassettes = new ChatModelCassettes(context.getEnvironment(), onlyReplays);
        context.getBeanFactory().registerSingleton("aetherChatModelCassettes", cassettes);
        context.getBeanFactory().addBeanPostProcessor(cassettes);
    }
}
