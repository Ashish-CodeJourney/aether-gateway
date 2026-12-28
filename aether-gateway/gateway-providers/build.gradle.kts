dependencies {
    api(project(":gateway-core"))
    implementation("org.springframework:spring-web")
    implementation("org.springframework:spring-webflux")
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.mockwebserver)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    inputs.files(rootProject.file("../README.md"), rootProject.file("../docs/guides/providers.md"), rootProject.file("../docs/guides/api.md"))
        .withPropertyName("providerSupportMatrices")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
