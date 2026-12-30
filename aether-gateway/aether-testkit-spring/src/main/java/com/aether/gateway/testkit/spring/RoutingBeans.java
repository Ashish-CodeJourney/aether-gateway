package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import com.aether.gateway.starter.AetherRouter;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Puts the test's routing in place of the application's before any bean
 * is made. The application's own repository, which looks up hosts and
 * holds the real providers, stays under another name that nothing is
 * injected with, and is made only for a recording.
 */
final class RoutingBeans implements BeanFactoryPostProcessor {

    private static final String REAL = ".aether-testkit-real";

    private final Supplier<TestRouting> inTests;
    private final List<String> realRepositories = new CopyOnWriteArrayList<>();
    private volatile ConfigurableListableBeanFactory beans;

    RoutingBeans(Supplier<TestRouting> inTests) {
        this.inTests = inTests;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        beans = beanFactory;
        refuseAnotherRouter(beanFactory);
        BeanDefinitionRegistry definitions = (BeanDefinitionRegistry) beanFactory;
        Arrays.stream(beanFactory.getBeanNamesForType(RoutingPolicyRepository.class, true, false))
                .filter(beanFactory::containsBeanDefinition)
                .forEach(name -> replace(name, definitions));
    }

    /** The provider production would call. */
    Optional<ProviderAdapter> realProvider(String name) {
        return realRepositories.stream()
                .map(repository -> beans.getBean(repository, RoutingPolicyRepository.class))
                .flatMap(repository -> repository.adapterFor(name).stream())
                .findFirst();
    }

    private static void refuseAnotherRouter(ConfigurableListableBeanFactory beans) {
        List<String> others = Arrays.stream(beans.getBeanNamesForType(AetherRouter.class, true, false))
                .filter(name -> !name.equals(GatewaySliceCustomizer.ROUTER))
                .toList();
        if (!others.isEmpty()) {
            throw new IllegalStateException("The application defines its own AetherRouter (" + others.stream().collect(Collectors.joining(", "))
                    + "), and @AetherSpringTest cannot answer for it: it puts a router of its own in place of the starter's, and calls through the "
                    + "application's would reach real providers. Leave that bean out of this test, for instance with a profile, or define the "
                    + "ChatCompletionUseCase, ChatStreamUseCase or EmbeddingUseCase the application needs around the AetherRouter it is given.");
        }
    }

    private void replace(String name, BeanDefinitionRegistry definitions) {
        AbstractBeanDefinition real = (AbstractBeanDefinition) definitions.getBeanDefinition(name);
        AbstractBeanDefinition aside = real.cloneBeanDefinition();
        aside.setAutowireCandidate(false);
        aside.setPrimary(false);
        aside.setLazyInit(true);
        RootBeanDefinition inTest = new RootBeanDefinition(RoutingPolicyRepository.class, inTests::get);
        inTest.setPrimary(real.isPrimary());
        inTest.setLazyInit(true);
        definitions.removeBeanDefinition(name);
        definitions.registerBeanDefinition(name, inTest);
        definitions.registerBeanDefinition(name + REAL, aside);
        realRepositories.add(name + REAL);
    }
}
