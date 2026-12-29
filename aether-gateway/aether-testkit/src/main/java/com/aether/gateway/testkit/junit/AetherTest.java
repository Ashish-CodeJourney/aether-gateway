package com.aether.gateway.testkit.junit;

import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Gives every test in the class its own {@code AetherTestGateway} on its
 * own {@code MockLlm} providers. Take them as method parameters or
 * instance fields:
 *
 * <pre>{@code
 * @AetherTest
 * class RefundAssistantTest {
 *     @Test
 *     void answersFromTheFallbackWhenThePrimaryIsDown(
 *             AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
 *         primary.alwaysFails(Failure.serviceUnavailable());
 *         fallback.alwaysReplies("Refund approved");
 *         ...
 *     }
 * }
 * }</pre>
 *
 * Nothing is shared between tests, so tests can run in parallel. When a
 * test ends its gateway is closed, and the test fails if a mock received
 * a request no rule matched and the error was swallowed.
 *
 * <p>On a test method the annotation replaces the class's settings for
 * that test. A {@code @Nested} class without its own annotation uses its
 * enclosing class's. A timeout budget, routes, prices, quotas or circuit
 * settings are set by a method marked {@link AetherConfigure}. A test that
 * sends a request no rule matches on purpose calls
 * {@code gateway.expectUnmatchedRequests()}.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@ExtendWith(AetherExtension.class)
public @interface AetherTest {

    /** Names of the mock providers, in failover order: the first is the primary. Every model routes to them in this order. */
    String[] providers() default {"primary", "fallback"};

    /**
     * How many times the router retries a provider after a retryable
     * failure before moving to the next. 0 by default, so one scripted
     * failure is one call and a failover; the starter uses 1.
     */
    int maxRetriesPerProvider() default 0;
}
