package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMode;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The cassette of a test. With {@link AetherSpringTest} it makes the
 * providers of the application's routing file answer from the recording
 * instead of a script; recording calls the providers the application
 * itself would call, with its keys. With {@link SpringAiCassettes} it is
 * optional and only changes the defaults.
 *
 * <p>Each test has its own cassette,
 * {@code src/test/resources/aether-cassettes/<TestClass>/<method>.json};
 * an invocation of a repeated or parameterized test adds its number. A
 * test replays unless it is told to record, and a cassette is written
 * only if the test passes.
 *
 * <p>On a method the annotation replaces the one on the class. A
 * {@code @Nested} class without its own uses its enclosing class's.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface AetherCassette {

    /**
     * The cassette's name, without {@code .json}. On a method it names
     * that test's cassette, and an invocation of a repeated or
     * parameterized test adds its number. On a class it names the directory holding one
     * cassette per test method. Empty means the test class's name, then
     * the method's.
     */
    String value() default "";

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
     */
    CassetteMode mode() default CassetteMode.REPLAY;

    /** Request fields left out of matching, as a mismatch message writes them: {@code temperature}, {@code messages[0].content}. */
    String[] ignore() default {};

    /** Also require the provider, or the name of the {@code ChatModel} bean, to be the recorded one. */
    boolean matchProvider() default false;

    /** Fields left out of the cassette, as paths into an interaction: {@code response.id}, {@code request.messages[*].attachments[*].data}. */
    String[] excludeFields() default {};

    /**
     * Whether personal data (email addresses, phone and card numbers and
     * the like) is replaced by placeholders such as {@code [EMAIL_1]},
     * which the test then sees as well, while it records and while it
     * replays. Turn it off for test data that looks personal and that the
     * test needs as it is. Keys and other secrets are masked regardless.
     */
    boolean maskPersonalData() default true;

    /**
     * Settings that are not secrets although their names sound like it,
     * such as {@code cache.key} or {@code CACHE_KEY}: their values stay in
     * the cassette and in what the application sees. A key the
     * application calls its providers with through Aether is masked
     * regardless.
     */
    String[] notSecret() default {};

    /**
     * More settings whose values are secrets: the name of a property or an
     * environment variable, such as {@code crm.pin}. Each value needs 6
     * characters or more. A name that is not set stops a recording, as a
     * typing error would leave the secret in the cassette.
     */
    String[] alsoSecret() default {};

    /**
     * Texts that must not be in the cassette, as they are, such as the
     * name of a customer. Each needs 6 characters or more. Do not write a
     * real key here: name its setting in {@link #alsoSecret()}.
     */
    String[] alsoSecretValues() default {};
}
