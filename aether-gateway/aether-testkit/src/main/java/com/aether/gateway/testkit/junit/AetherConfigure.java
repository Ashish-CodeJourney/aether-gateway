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
 * annotations name; what the method sets replaces them. In a
 * {@code @Nested} class the enclosing class's method runs first, then the
 * nested class's own.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AetherConfigure {
}
