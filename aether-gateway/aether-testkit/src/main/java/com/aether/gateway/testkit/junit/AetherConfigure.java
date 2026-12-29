package com.aether.gateway.testkit.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the method of a test class that sets up the gateway
 * {@link AetherTest} or {@link AetherReplay} creates: its timeout budget,
 * routes, prices, circuit breaker, quota or further providers.
 *
 * <pre>{@code
 * @AetherConfigure
 * void tenSecondsForEachCall(AetherTestGateway.Builder gateway) {
 *     gateway.timeoutBudget(Duration.ofSeconds(10));
 * }
 * }</pre>
 *
 * The method takes the {@code AetherTestGateway.Builder}, returns nothing,
 * and runs once for each test, before the gateway exists: injected fields
 * are not set yet. The builder already has the providers and retries the
 * annotations name. A setting the method makes, such as the retries,
 * replaces the one that was there. A provider is added after those that
 * are there and never replaces one: a second provider of the same name is
 * an error. To build a provider here, leave its name out of
 * {@code @AetherTest(providers = ...)}.
 *
 * <p>In a {@code @Nested} class the enclosing class's method runs first,
 * then the nested class's own. That holds also when the nested class has
 * an {@code @AetherTest} of its own: its providers and retries take the
 * place of the enclosing class's annotation, and the enclosing class's
 * method still runs on them. A route set there must therefore name only
 * providers that the nested class has too.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AetherConfigure {
}
