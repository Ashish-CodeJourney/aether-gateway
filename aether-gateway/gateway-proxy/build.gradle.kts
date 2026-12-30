plugins {
    alias(libs.plugins.springBoot)
}

dependencies {
    implementation(project(":gateway-core"))
    implementation(project(":gateway-router"))
    implementation(project(":gateway-providers"))
    implementation(project(":gateway-cache"))
    implementation(project(":gateway-quota"))
    implementation(project(":gateway-registry"))
    implementation(project(":gateway-observability"))
    implementation(project(":gateway-sqlite"))
    implementation(project(":gateway-admin"))

    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.bulkhead)
    // Phase 08 (M5): F6.1 metrics (Prometheus-scraped via /actuator/prometheus)
    // and F6.5 tracing.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    // Spring Boot 4's modular autoconfigure split Flyway support into its
    // own module (spring-boot-flyway), no longer pulled in transitively
    // by spring-boot-starter-jdbc; without it FlywayAutoConfiguration is
    // never even a candidate, and migrations silently never run.
    implementation("org.springframework.boot:spring-boot-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // One table of scenarios is read off the gateway's surfaces and the TestKit's.
    testImplementation(project(":aether-testkit"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    integrationTestImplementation(libs.testcontainers.junit.jupiter)
    integrationTestImplementation(libs.testcontainers.postgresql)
}

tasks.test {
    inputs.files(
        rootProject.file("../docs/guides/observability.md"),
        rootProject.file("../docs/configuration.md"),
        rootProject.file("../docs-site/astro.config.mjs"),
    )
        .withPropertyName("documentationReferences")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.file("../docs-site/src/content/docs"))
        .withPropertyName("docsSitePages")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

springBoot {
    mainClass.set("com.aether.gateway.proxy.AetherGatewayApplication")
}

// db/migrations/ at the repo root is the single source of truth for the
// schema; copy it onto
// the classpath under Flyway's expected db/migration convention rather
// than duplicating the SQL files inside this module.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.projectDir.parentFile.resolve("db/migrations")) {
        into("db/migration")
    }
}

