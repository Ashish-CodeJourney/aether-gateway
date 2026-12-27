package com.aether.gateway.testkit.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code MockLlm} parameter or instance field of an
 * {@link AetherTest} test to be filled with the test gateway's mock
 * provider of this name.
 */
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AetherMock {

    /** The provider name, one of {@link AetherTest#providers()}. */
    String value();
}
