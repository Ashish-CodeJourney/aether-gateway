// aether-spring-ai: Spring AI's ChatModel and EmbeddingModel on top of
// Aether's in-process routing (ADR-037). Optional: the starter never
// depends on it, and it depends on the gateway core's ports only, so it
// works on the starter's beans, on the TestKit's gateway or on a router
// wired by hand.
//
// Spring Boot is compileOnly: the auto-configuration only ever loads
// inside a Boot application, which brings Boot itself.

dependencies {
    api(project(":gateway-core"))
    api("org.springframework.ai:spring-ai-model")
    api("org.springframework.ai:spring-ai-retry")
    implementation("tools.jackson.core:jackson-databind")
    compileOnly("org.springframework.boot:spring-boot-autoconfigure")

    testImplementation(project(":aether-testkit"))
    testImplementation(project(":aether-spring-boot-starter"))
    testImplementation("org.springframework.ai:spring-ai-client-chat")
    testImplementation("org.springframework.ai:spring-ai-autoconfigure-model-chat-client")
    testImplementation("org.springframework.ai:spring-ai-autoconfigure-model-tool")
    testImplementation("org.springframework.ai:spring-ai-model-chat-memory-repository-jdbc")
    testRuntimeOnly("org.xerial:sqlite-jdbc")
    testImplementation(libs.mockwebserver)
    testImplementation(project(":gateway-router"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.projectreactor:reactor-test")
    testImplementation("io.micrometer:micrometer-observation-test")
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.archunit.junit5)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Spring AI binds a tool call's arguments to a @Tool method by parameter
// name, as Spring Boot's own build plugin sets up for an application.
tasks.named<JavaCompile>("compileTestJava") {
    options.compilerArgs.add("-parameters")
}

// AetherSpringAiPublishedPomTest reads the POM this module publishes.
tasks.withType<Test>().matching { it.name == "test" || it.name == "testJava21" }.configureEach {
    val pom = layout.buildDirectory.file("publications/maven/pom-default.xml")
    dependsOn(tasks.matching { it.name == "generatePomFileForMavenPublication" })
    inputs.file(pom).withPropertyName("publishedPom").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aether.springai.pom", pom.get().asFile.absolutePath)
}

// SpringAiDocumentationTest reads the documentation.
tasks.withType<Test>().configureEach {
    inputs.files(
        rootProject.file("../docs/configuration.md"),
        rootProject.file("../docs/guides/spring-ai.md"),
        rootProject.file("../docs/adr/007-spring-ai-scope-embeddings-only.md"),
        rootProject.file("../docs/adr/037-spring-ai-chat-model-on-aether-routing.md"),
        rootProject.file("../docs-site/astro.config.mjs"),
    ).withPropertyName("documentation").withPathSensitivity(PathSensitivity.RELATIVE)
}
