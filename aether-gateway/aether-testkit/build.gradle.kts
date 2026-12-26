// aether-testkit: deterministic, in-process testing for applications built
// on Aether (ADR-035). A test library: consumers put it on their test
// classpath, never in production code.
//
// JUnit Jupiter and AssertJ are compileOnly. Only the classes under
// com.aether.gateway.testkit.junit and com.aether.gateway.testkit.assertj
// use them (TestKitArchitectureTest), so MockLlm and AetherTestGateway work
// with any test framework, and TestKit never pins or adds a JUnit or
// AssertJ version to a consumer's build.

configurations.all {
    exclude(group = "org.springframework.boot", module = "spring-boot-starter-data-redis")
}

dependencies {
    api(project(":gateway-core"))
    implementation(project(":gateway-router"))
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.bulkhead)
    compileOnly("org.junit.jupiter:junit-jupiter-api")
    compileOnly(libs.assertj.core)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.archunit.junit5)
    testImplementation("org.junit.platform:junit-platform-testkit")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
