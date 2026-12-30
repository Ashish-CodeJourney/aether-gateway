package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes every Spring AI {@code ChatModel} bean of a Spring test answer
 * from a cassette, a recording of real calls kept in a JSON file beside
 * the tests. It works for any Spring AI application, whichever providers
 * it uses, and needs neither Aether's starter nor a routing file.
 *
 * <pre>{@code
 * @SpringBootTest
 * @SpringAiCassettes
 * class OrderAssistantTest {
 *
 *     @Autowired OrderAssistant assistant;
 *
 *     @Test
 *     void cancelsAnOrder() {
 *         assertThat(assistant.ask("Cancel order 42")).contains("cancelled");
 *     }
 * }
 * }</pre>
 *
 * Run the test once with the real key and
 * {@code -Daether.testkit.mode=record}. That calls the provider and, if
 * the test passes, writes
 * {@code src/test/resources/aether-cassettes/OrderAssistantTest/cancelsAnOrder.json}.
 * Commit the file. Every other run replays it: no provider is called and
 * no key is needed, because each {@code spring.ai.*.api-key} property a
 * model starter has is given a stand-in value. A request that was not
 * recorded fails the test with what was asked and what is recorded.
 * Recording is refused on a CI service.
 *
 * <p>While recording, the model is asked what it is asked in production,
 * and the application gets the answer in its recorded form. Options that
 * only one provider has, and a model's reasoning, are neither recorded
 * nor compared: record again after changing them.
 *
 * <p>{@link AetherCassette} names the cassette, or changes how requests
 * are matched and what is masked. Take a {@code CassetteSession}
 * parameter to look at the cassette in the test.
 *
 * <p>Inject the interface {@code ChatModel}, or a {@code ChatClient}, not
 * a provider's own class: the recorded model stands in front of the
 * provider's. Embedding, image and audio models are left alone.
 *
 * <p>Tests that share a context share its models, so in parallel
 * execution they take turns; tests on different contexts run at the same
 * time.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@ExtendWith(AetherSpringExtension.class)
@ResourceLock(providers = SharedContextLocks.class)
public @interface SpringAiCassettes {
}
