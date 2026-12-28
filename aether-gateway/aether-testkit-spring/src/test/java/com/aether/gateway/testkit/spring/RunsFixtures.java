package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.parallel.ResourceLock;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * For a test that starts a JUnit engine of its own. Two engines do not
 * know of each other's locks and share Spring's context cache, so only
 * one runs at a time. A build has one engine and does not need this.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ResourceLock("fixtures")
@interface RunsFixtures {
}
