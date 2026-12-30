package com.aether.gateway.testkit.spring;

import com.aether.gateway.starter.AetherRouter;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Registers the slice before the application's own configuration is read,
 * so the starter's router backs off for it. Two that agree on the
 * application's own Spring AI models are equal, so the annotation does
 * not keep their test classes from sharing a context.
 */
record GatewaySliceCustomizer(boolean refusesOwnSpringAiModels) implements ContextCustomizer {

    static final String ROUTER = "aetherTestRouter";

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
        GatewaySlice slice = new GatewaySlice(context);
        context.addBeanFactoryPostProcessor(slice.routingBeans());
        context.getBeanFactory().registerSingleton("aetherTestSlice", slice);
        AetherRouter router = slice.router();
        context.getBeanFactory().registerSingleton(ROUTER, router);
        if (refusesOwnSpringAiModels && context.getBeanFactory() instanceof BeanDefinitionRegistry definitions) {
            definitions.registerBeanDefinition("aetherTestOwnSpringAiModels",
                    new RootBeanDefinition(OwnSpringAiModels.class, () -> new OwnSpringAiModels(context.getBeanFactory())));
        }
    }
}
