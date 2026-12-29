package com.aether.gateway.testkit.spring;

import com.aether.gateway.starter.AetherRouter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * Registers the slice before the application's own configuration is read,
 * so the starter's router backs off for it. It has no settings, which
 * makes every one equal to every other: the annotation alone never keeps
 * two test classes from sharing a context.
 */
record GatewaySliceCustomizer() implements ContextCustomizer {

    static final String ROUTER = "aetherTestRouter";

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
        GatewaySlice slice = new GatewaySlice(context);
        context.addBeanFactoryPostProcessor(slice.routingBeans());
        context.getBeanFactory().registerSingleton("aetherTestSlice", slice);
        AetherRouter router = slice.router();
        context.getBeanFactory().registerSingleton(ROUTER, router);
    }
}
