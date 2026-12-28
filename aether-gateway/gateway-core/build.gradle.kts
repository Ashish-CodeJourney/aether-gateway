// gateway-core: the hexagon. Depends on nothing but the JDK in the main
// source set (ADR-001). Test scope pulls in every other module purely so
// the ArchUnit suite below can scan their compiled classes; this does not
// affect the production JAR, which stays dependency-free.

dependencies {
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.archunit.junit5)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    testImplementation(project(":gateway-router"))
    testImplementation(project(":gateway-proxy"))
    testImplementation(project(":gateway-providers"))
    testImplementation(project(":gateway-cache"))
    testImplementation(project(":gateway-quota"))
    testImplementation(project(":gateway-registry"))
    testImplementation(project(":gateway-observability"))
    testImplementation(project(":gateway-sqlite"))
    testImplementation(project(":gateway-admin"))
}

// The conventions tests read the production sources of every module
// (string literals shown to users, Javadoc of the published API), the
// guide examples in the modules' tests, and the documentation pages that
// messages link to and the examples are shown in.
tasks.test {
    inputs.files(fileTree(rootDir) { include("*/src/test/java/**/guide/*.java") })
        .withPropertyName("guideExamples")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree(rootDir) { include("*/src/main/java/**/*.java") })
        .withPropertyName("productionSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootProject.file("../docs"))
        .withPropertyName("documentation")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.file("build.gradle.kts"))
        .withPropertyName("publishedModules")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
