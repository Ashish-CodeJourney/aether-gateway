// CachePort and its pgvector/Redis implementation: Phase 07 (M4).
// ADR-007, ADR-040: spring-ai-transformers is here for what it brings
// with it, ONNX Runtime and DJL's Hugging Face tokenizer at versions
// that work together; EmbeddingGenerator runs the model with those
// directly (in-process ONNX, F4.3). The vector store is hand-built on
// JdbcClient, not Spring AI's VectorStore abstraction.

dependencies {
    api(project(":gateway-core"))
    implementation(project(":gateway-sqlite"))
    implementation(libs.spring.ai.transformers)
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.testcontainers)
    testImplementation(libs.testcontainers.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    integrationTestImplementation(libs.testcontainers.postgresql)
    integrationTestImplementation("org.flywaydb:flyway-core")
    integrationTestImplementation("org.flywaydb:flyway-database-postgresql")
    // Corpus JSONL parsing for the M4 threshold sweep (ThresholdSweepTest) only.
    integrationTestImplementation("tools.jackson.core:jackson-databind")
    integrationTestRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<Test>("integrationTest") {
    inputs.property("benchResultsDir", providers.environmentVariable("AETHER_BENCH_RESULTS_DIR").orElse(""))
}

tasks.register<JavaExec>("warmModelCache") {
    description = "Downloads the pinned embedding model and its tokenizer into -PmodelCacheDir."
    classpath = sourceSets["integrationTest"].runtimeClasspath
    mainClass.set("com.aether.gateway.cache.ModelCacheWarmer")
    args(providers.gradleProperty("modelCacheDir").getOrElse(""))
}

// One copy of the pinned model files' checksums (embedding-model.lock at
// the Gradle root) serves the gateway, the image build and the fetch
// script; the gateway reads it from the classpath.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("embedding-model.lock")) {
        into("com/aether/gateway/cache")
    }
}
