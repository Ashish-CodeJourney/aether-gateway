// The starter wires in-memory stores only. The internal modules it reuses
// also hold the gateway's durable stores, so what those need is excluded
// here; the exclusions are written into the published POM and module
// metadata, and StarterPublishedDependenciesTest fails if a JDBC driver or
// a database client comes back.
configurations.all {
    exclude(group = "org.xerial", module = "sqlite-jdbc")
    exclude(group = "org.springframework.boot", module = "spring-boot-starter-jdbc")
    exclude(group = "org.springframework.boot", module = "spring-boot-starter-data-redis")
    exclude(group = "org.springframework.ai", module = "spring-ai-transformers")
    exclude(group = "org.postgresql", module = "postgresql")
}

dependencies {
    api(project(":gateway-core"))
    implementation(project(":gateway-router"))
    implementation(project(":gateway-providers"))
    implementation(project(":gateway-cache"))
    implementation(project(":gateway-quota"))
    implementation(project(":gateway-observability"))
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework:spring-web")
    implementation("org.springframework:spring-webflux")
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.bulkhead)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.mockwebserver)
    // ApplicationUseCaseBeansTest: the TestKit gateway as an application bean
    // in place of the starter's router. Test scope only (ADR-035).
    testImplementation(project(":aether-testkit"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// StarterPublishedDependenciesTest reads the POM the starter publishes and
// the runtime classpath it resolves to, and fails if either holds a test
// library (ADR-035), a JDBC driver or database client (#204), or a library
// family the guide does not list.
val runtimeClasspathReport = layout.buildDirectory.file("reports/runtime-classpath.txt")
val writeRuntimeClasspath = tasks.register("writeRuntimeClasspath") {
    val components = configurations.runtimeClasspath.flatMap { classpath ->
        classpath.incoming.artifacts.resolvedArtifacts.map { artifacts ->
            artifacts.map { it.id.componentIdentifier.displayName }.distinct().sorted()
        }
    }
    inputs.property("components", components)
    outputs.file(runtimeClasspathReport)
    doLast {
        outputs.files.singleFile.writeText(components.get().joinToString("\n"))
    }
}

tasks.withType<Test>().matching { it.name == "test" || it.name == "testJava21" }.configureEach {
    val pom = layout.buildDirectory.file("publications/maven/pom-default.xml")
    dependsOn(tasks.matching { it.name == "generatePomFileForMavenPublication" }, writeRuntimeClasspath)
    inputs.file(pom).withPropertyName("publishedPom").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(runtimeClasspathReport).withPropertyName("runtimeClasspathReport").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aether.starter.pom", pom.get().asFile.absolutePath)
    // The guide lists the library families the starter brings; the test
    // holds the list and the classpath to each other.
    val guide = rootProject.file("../docs/spring-boot-starter.md")
    inputs.file(guide).withPropertyName("starterGuide").withPathSensitivity(PathSensitivity.RELATIVE)
    // ResilienceSettingsTest compares the starter's settings with the gateway's.
    inputs.files(rootProject.file("../docs/configuration.md"), rootProject.file("gateway-proxy/src/main/resources/application.yml"))
        .withPropertyName("gatewaySettings").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("aether.starter.guide", guide.absolutePath)
    systemProperty("aether.starter.runtimeClasspath", runtimeClasspathReport.get().asFile.absolutePath)
}
