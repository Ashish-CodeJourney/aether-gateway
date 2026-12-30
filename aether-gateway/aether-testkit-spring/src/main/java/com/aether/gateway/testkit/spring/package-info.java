/**
 * The TestKit in a Spring Boot test.
 *
 * <ul>
 *   <li>{@link com.aether.gateway.testkit.spring.AetherSpringTest @AetherSpringTest}, for an
 *       application on {@code aether-spring-boot-starter}: scripted providers behind the
 *       application's own routing file.</li>
 *   <li>{@link com.aether.gateway.testkit.spring.SpringAiCassettes @SpringAiCassettes}, for any
 *       Spring AI application: its {@code ChatModel} calls recorded once and replayed after that
 *       with no key and no network. It needs neither the starter nor a routing file.</li>
 *   <li>{@link com.aether.gateway.testkit.spring.AetherCassette @AetherCassette}, the cassette a
 *       test uses.</li>
 * </ul>
 *
 * Tests need no {@code @DirtiesContext}: classes whose configuration is
 * otherwise the same share one application context, and what a test
 * scripts, sends and breaks is gone when the next one starts.
 */
package com.aether.gateway.testkit.spring;
