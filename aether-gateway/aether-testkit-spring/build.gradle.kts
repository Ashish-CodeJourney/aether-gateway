// aether-testkit-spring: the TestKit in a Spring Boot test (ADR-044). Two
// uses that do not need each other: scripted providers behind an
// application's own routing file, for users of the starter, and recorded
// ChatModel calls, for any Spring AI application.
//
// Only the TestKit is a dependency. Everything else is compileOnly: a test
// has Spring Boot, JUnit and AssertJ already, and an application that has
// only the starter, or only Spring AI, must not get the other one from its
// test library. starterOnlyTest and springAiOnlyTest run on those two
// classpaths.

configurations.all {
    exclude(group = "org.springframework.boot", module = "spring-boot-starter-data-redis")
}

dependencies {
    api(project(":aether-testkit"))
    implementation(project(":gateway-router"))
    compileOnly(project(":aether-spring-boot-starter"))
    compileOnly("org.springframework.boot:spring-boot-autoconfigure")
    compileOnly("org.springframework:spring-test")
    compileOnly("org.springframework.ai:spring-ai-model")
    compileOnly("org.junit.jupiter:junit-jupiter-api")
    compileOnly(libs.resilience4j.circuitbreaker)
    compileOnly(libs.resilience4j.bulkhead)

    testImplementation(project(":aether-spring-boot-starter"))
    testImplementation(project(":aether-spring-ai"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.ai:spring-ai-client-chat")
    testImplementation("org.springframework.ai:spring-ai-starter-model-openai")
    testImplementation("org.springframework.ai:spring-ai-starter-model-anthropic")
    testImplementation("org.springframework.ai:spring-ai-starter-model-mistral-ai")
    testImplementation("org.springframework.ai:spring-ai-starter-model-deepseek")
    testImplementation("org.springframework.ai:spring-ai-starter-model-ollama")
    testImplementation("org.springframework.ai:spring-ai-starter-model-google-genai")
    testImplementation("io.projectreactor:reactor-test")
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.mockwebserver)
    testImplementation("org.junit.platform:junit-platform-testkit")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<JavaCompile>("compileTestJava") {
    options.compilerArgs.add("-parameters")
}

// The same compiled tests on the classpath of an application that uses only
// one of the two libraries.
fun registerClasspathTest(taskName: String, kind: String, what: String, absent: Regex) {
    val testClasses = sourceSets["test"]
    val task = tasks.register<Test>(taskName) {
        description = what
        group = "verification"
        testClassesDirs = testClasses.output.classesDirs
        classpath = testClasses.runtimeClasspath.filter { !absent.containsMatchIn(it.invariantSeparatorsPath) }
        systemProperty("aether.testkit.spring.classpath", kind)
        include("**/classpath/**")
        shouldRunAfter(tasks.named("test"))
    }
    tasks.named("check") { dependsOn(task) }
}
registerClasspathTest("starterOnlyTest", "starter-only", "Runs the slice without Spring AI on the classpath.", Regex("spring-ai"))
registerClasspathTest("springAiOnlyTest", "spring-ai-only", "Runs record and replay without the starter on the classpath.",
    Regex("aether-spring-boot-starter|aether-spring-ai|gateway-(providers|cache|quota|observability)"))

// TestKitSpringPublishedPomTest reads the POM this module publishes.
tasks.withType<Test>().matching { it.name == "test" || it.name == "testJava21" }.configureEach {
    val pom = layout.buildDirectory.file("publications/maven/pom-default.xml")
    dependsOn(tasks.matching { it.name == "generatePomFileForMavenPublication" })
    inputs.file(pom).withPropertyName("publishedPom").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aether.testkit.spring.pom", pom.get().asFile.absolutePath)
}
