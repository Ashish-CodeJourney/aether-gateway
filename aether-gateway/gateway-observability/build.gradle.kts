// RequestLogPort, MetricsPort, and CostModelPort implementations: Phase 08 (M5).
// ADR-009: cost model math itself lives in gateway-core as pure logic;
// this module only supplies persistence, metric emission, and config
// loading, all adapter concerns.

dependencies {
    api(project(":gateway-core"))
    implementation(project(":gateway-sqlite"))
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("io.micrometer:micrometer-core")
    implementation("io.micrometer:micrometer-tracing")
    implementation("io.micrometer:context-propagation")
    // Only where the application or the gateway brings OpenTelemetry itself.
    compileOnly("io.opentelemetry:opentelemetry-context")
    implementation("org.yaml:snakeyaml")
    implementation("tools.jackson.core:jackson-databind")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation("io.micrometer:micrometer-tracing-test")
    testImplementation("io.opentelemetry:opentelemetry-context")
    testImplementation(libs.mockwebserver)
    testImplementation(libs.testcontainers)
    testImplementation(libs.testcontainers.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    integrationTestImplementation(libs.testcontainers.postgresql)
    integrationTestImplementation("org.flywaydb:flyway-core")
    integrationTestImplementation("org.flywaydb:flyway-database-postgresql")
    integrationTestRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The price list the gateway ships, inside the jar for applications that
// embed the router (BuiltInPrices). Copied, not duplicated, so the two
// cannot differ.
tasks.processResources {
    from(rootProject.layout.projectDirectory.file("cost-model.yaml")) {
        into("com/aether/gateway/observability")
        rename { "built-in-prices.yaml" }
    }
}
