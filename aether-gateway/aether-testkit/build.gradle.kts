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
    // RealAdapterParityTest: the failures MockLlm simulates are compared
    // with what a real adapter returns for the same fault on a local socket.
    testImplementation(project(":gateway-providers"))
    testImplementation("org.springframework:spring-web")
    testImplementation("org.springframework:spring-webflux")
    testImplementation(libs.mockwebserver)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().matching { it.name == "test" || it.name == "testJava21" }.configureEach {
    val pom = layout.buildDirectory.file("publications/maven/pom-default.xml")
    dependsOn(tasks.matching { it.name == "generatePomFileForMavenPublication" })
    inputs.file(pom).withPropertyName("publishedPom").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.file("../docs/guides/testkit.md")).withPropertyName("testKitGuide").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aether.testkit.pom", pom.get().asFile.absolutePath)
}
