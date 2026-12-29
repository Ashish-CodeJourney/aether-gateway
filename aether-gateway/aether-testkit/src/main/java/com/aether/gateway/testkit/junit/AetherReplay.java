package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.cassette.CassetteMode;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes the providers of a test's {@code AetherTestGateway} answer from
 * a cassette: recorded exchanges with real providers, kept in a JSON
 * file beside the tests. A test replays unless it is told to record, and
 * replay never touches the network.
 *
 * <pre>{@code
 * @AetherReplay(live = LiveOpenAi.class)
 * class OrderAssistantTest {
 *     @Test
 *     void cancelsAnOrder(AetherTestGateway gateway) {
 *         assertThat(gateway.chat("gpt-4o", "Cancel order 42").text()).contains("cancelled");
 *     }
 * }
 * }</pre>
 *
 * Each test has its own cassette,
 * {@code src/test/resources/aether-cassettes/<TestClass>/<method>.json}.
 * An invocation of a repeated or parameterized test adds its number:
 * {@code <method>-1.json}, {@code <method>-2.json}. Two test methods of
 * the same name in one class must each name their cassette. In replay a
 * cassette that is not in the directory is read from the test classpath,
 * so a test does not depend on the JVM's working directory.
 * Run a test once with {@code -Daether.testkit.mode=record} to create
 * it; that run calls the adapters {@link #live()} creates, and writes
 * the cassette only if the test passes. A request the cassette did not
 * record fails the test with a diff against the closest recording.
 *
 * <p>While recording, a test is given what it will be given on replay:
 * masked values as their placeholders, excluded fields left out, and a
 * stream once it has ended. The provider still gets its own words back
 * when the test sends an earlier answer back as the message object it
 * was given. Any other message is sent as it is, and if it holds a
 * placeholder, the recording fails.
 *
 * <p>The provider names and retry count come from {@link AetherTest}
 * when it is present too. On a test method the annotation replaces the
 * class's; a {@code @Nested} class without its own uses its enclosing
 * class's. Take a {@code CassetteSession} parameter to inspect the
 * cassette, for example its unused interactions. Each test has its own
 * session, so tests can run in parallel.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@ExtendWith(AetherExtension.class)
public @interface AetherReplay {

    /**
     * The cassette's name, without {@code .json}. On a method it names
     * that test's cassette. On a class it names the directory holding
     * one cassette per test method. Empty means the test class's name,
     * then the method's.
     */
    String cassette() default "";

    /**
     * The directory cassettes are kept in. Empty means the
     * {@code aether.testkit.cassettes.dir} system property, or
     * {@code src/test/resources/aether-cassettes}.
     */
    String dir() default "";

    /**
     * What to do when nothing on the command line says otherwise. The
     * {@code aether.testkit.mode} system property and the
     * {@code AETHER_TESTKIT_MODE} environment variable win over this.
     * Recording is refused when the {@code CI} environment variable is
     * set.
     */
    CassetteMode mode() default CassetteMode.REPLAY;

    /** Request fields left out of matching, as a mismatch message writes them: {@code temperature}, {@code messages[0].content}. */
    String[] ignore() default {};

    /** Also require the provider name to be the recorded one. Off by default, so a cassette survives a renamed or replaced provider. */
    boolean matchProvider() default false;

    /** Fields left out of the cassette, as paths into an interaction: {@code response.id}, {@code request.messages[*].attachments[*].data}. */
    String[] excludeFields() default {};

    /**
     * Record how long each call and each stream chunk took, and in replay
     * let that time pass on the gateway's virtual clock, so a test can
     * assert on latency and timeouts. Off by default: timings differ on
     * every recording, and replay is instant without them.
     */
    boolean timings() default false;

    /** Creates the real adapters to record from. Not needed to replay. */
    Class<? extends LiveProviders> live() default LiveProviders.None.class;
}
