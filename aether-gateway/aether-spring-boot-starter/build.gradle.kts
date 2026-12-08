configurations.all {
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
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
