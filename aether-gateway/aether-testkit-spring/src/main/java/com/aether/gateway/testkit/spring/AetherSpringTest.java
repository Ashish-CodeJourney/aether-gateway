package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Puts a scripted {@code MockLlm} behind every provider the application's
 * own routing file names, in a test of an application that uses
 * {@code aether-spring-boot-starter}. The routes, the failover order, the
 * upstream models, the retries, the circuit breaker settings, the
 * timeouts and the prices are the application's; Aether calls no
 * provider, looks up no host and needs no key. Because of that a routing
 * file whose host leads to a private address passes here and is refused
 * in production.
 *
 * <pre>{@code
 * @SpringBootTest
 * @AetherSpringTest
 * class SupportAssistantTest {
 *
 *     @Autowired SupportAssistant assistant;
 *
 *     @Test
 *     void answersFromTheFallback(
 *             AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
 *         primary.alwaysFails(Failure.serviceUnavailable());
 *         fallback.alwaysReplies("We open at 9am.");
 *
 *         assertThat(assistant.answer("When do you open?")).isEqualTo("We open at 9am.");
 *         assertThatAether(gateway).failedOverFrom("primary").to("fallback");
 *     }
 * }
 * }</pre>
 *
 * Add it to {@code @SpringBootTest} or to a test slice such as
 * {@code @WebMvcTest}, which then gets the starter's beans too.
 *
 * <p>A test method, {@code @BeforeEach} or {@code @AfterEach} method can
 * take as parameters:
 * <ul>
 *   <li>{@code @AetherMock("name") MockLlm}, the mock behind the provider of that name;</li>
 *   <li>{@code AetherTestGateway}, the router the application's calls go through, with its call
 *       log, attempts, usage and cost, for {@code assertThatAether(gateway)};</li>
 *   <li>{@code VirtualClock}, the clock timeouts and open circuits are measured on;</li>
 *   <li>{@code CassetteSession}, when the test has an {@link AetherCassette}.</li>
 * </ul>
 * The first two can be instance fields as well.
 *
 * <p>Each test starts with unscripted mocks, an empty call log, closed
 * circuits and a new clock, on the same application context. A request no
 * script matches fails the test, also when the application caught the
 * error, unless the test calls {@code gateway.expectUnmatchedRequests()}.
 *
 * <p>With {@link AetherCassette} the providers answer from a recording
 * instead of a script.
 *
 * <p>Only calls through Aether are answered. An HTTP client of the
 * application's own reaches the network as it does in production. A
 * Spring AI model that does not go through Aether would too, so a context
 * with one does not start: see {@link #allowOwnSpringAiModels()}. A
 * recording run has such models; what they are asked is not in the
 * cassette.
 *
 * <p>Tests that share a context share its beans, so in parallel execution
 * they take turns; tests on different contexts run at the same time.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@ImportAutoConfiguration
@ExtendWith(AetherSpringExtension.class)
@ResourceLock(providers = SharedContextLocks.class)
public @interface AetherSpringTest {

    /**
     * Start the context although it has a Spring AI {@code ChatModel} or
     * {@code EmbeddingModel} that is not Aether's. For a test that mocks
     * such a model, or whose application wraps Aether's in its own.
     * Otherwise calling the model reaches its provider.
     */
    boolean allowOwnSpringAiModels() default false;
}
