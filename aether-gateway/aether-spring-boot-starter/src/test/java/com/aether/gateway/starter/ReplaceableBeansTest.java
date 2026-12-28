package com.aether.gateway.starter;

import com.aether.gateway.cache.inmemory.InMemoryExactMatchCache;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.inmemory.InMemoryRequestLog;
import com.aether.gateway.providers.echo.EchoProviderAdapter;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import com.aether.gateway.router.routing.RoutingPolicyRepository;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The audit behind "define your own bean to replace the starter's": every
 * bean the auto-configuration contributes is either replaceable, and
 * shown here to back off for an application bean of its type, or named as
 * internal. A new {@code @Bean} fails this test until it is put in one of
 * the two lists.
 */
class ReplaceableBeansTest {

    private record Replaceable<T>(Class<T> type, Supplier<T> applicationBean) {

        @Override
        public String toString() {
            return type.getSimpleName();
        }
    }

    private static final List<Class<?>> INTERNAL = List.of(AetherRouter.class);

    private static final ApplicationContextRunner RUNNER = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class))
            .withPropertyValues("aether.cost-model.location=classpath:cost-model.yaml");

    static Stream<Replaceable<?>> replaceableBeans() {
        InstantSource clock = InstantSource.system();
        return Stream.of(
                new Replaceable<>(InstantSource.class, () -> clock),
                new Replaceable<>(CircuitBreakerRegistry.class, CircuitBreakerRegistry::ofDefaults),
                new Replaceable<>(BulkheadRegistry.class, BulkheadRegistry::ofDefaults),
                new Replaceable<>(RetryBackoff.class, () -> new RetryBackoff(1, 2)),
                new Replaceable<>(ProviderCredentialStorePort.class, InMemoryCredentialStore::new),
                new Replaceable<>(ProviderCredentialVault.class,
                        () -> new ProviderCredentialVault(new InMemoryCredentialStore(), Optional.empty(), clock)),
                new Replaceable<>(RoutingPolicyRepository.class,
                        () -> new RoutingPolicyRepository(classpathFile("/routing.yaml"), provider -> new EchoProviderAdapter(provider.name()))),
                new Replaceable<>(ChatCompletionUseCase.class, () -> request -> null),
                new Replaceable<>(ChatStreamUseCase.class, () -> request -> subscriber -> {
                }),
                new Replaceable<>(EmbeddingUseCase.class, () -> request -> null),
                new Replaceable<>(CachePort.class, () -> new InMemoryExactMatchCache(1, 1024, clock)),
                new Replaceable<>(QuotaPort.class, () -> new InMemoryQuotaAdapter(clock)),
                new Replaceable<>(RequestLogPort.class, () -> new InMemoryRequestLog(1)),
                new Replaceable<>(CostModelPort.class, () -> (provider, model) -> Optional.empty()),
                new Replaceable<>(CostEstimator.class, () -> new CostEstimator((provider, model) -> Optional.empty())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("replaceableBeans")
    <T> void anApplicationBeanOfTheTypeIsTheOnlyOne(Replaceable<T> replaceable) {
        T own = replaceable.applicationBean().get();

        RUNNER.withBean("applicationBean", replaceable.type(), () -> own).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(replaceable.type());
            assertThat(context.getBean(replaceable.type())).isSameAs(own);
        });
    }

    @Test
    void everyBeanTheStarterContributesIsReplaceableOrNamedAsInternal() {
        List<Class<?>> replaceable = replaceableBeans().<Class<?>>map(Replaceable::type).toList();

        assertThat(beanMethods().map(Method::getReturnType))
                .containsExactlyInAnyOrderElementsOf(Stream.concat(replaceable.stream(), INTERNAL.stream()).toList());
        assertThat(beanMethods().filter(method -> method.isAnnotationPresent(ConditionalOnMissingBean.class)).map(Method::getReturnType))
                .containsExactlyInAnyOrderElementsOf(replaceable);
    }

    private static Stream<Method> beanMethods() {
        return Arrays.stream(AetherAutoConfiguration.class.getDeclaredMethods()).filter(method -> method.isAnnotationPresent(Bean.class));
    }

    private static Path classpathFile(String name) {
        try {
            return Path.of(ReplaceableBeansTest.class.getResource(name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
