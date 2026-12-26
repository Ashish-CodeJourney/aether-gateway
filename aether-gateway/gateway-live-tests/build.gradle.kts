// Live provider verification (issue #173): a test-only, never-published
// module that drives the real provider adapters against the real provider
// APIs. It has no main source set. `test` runs the harness's own unit tests
// plus a dry run of the suite against mock-provider, so the suite cannot
// rot; `liveTest` runs the suite for real, is driven entirely by
// AETHER_LIVE_* environment variables, and is deliberately not wired into
// `check` or `build`. See docs/guides/live-verification.md.

// The bootJar task is looked up at configuration time to wire it in as a
// task input, so that project must be configured first.
evaluationDependsOn(":mock-provider")

dependencies {
    testImplementation(project(":gateway-core"))
    testImplementation(project(":gateway-providers"))
    testImplementation("org.springframework:spring-web")
    testImplementation("org.springframework:spring-webflux")
    testImplementation("tools.jackson.core:jackson-databind")
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testImplementation(libs.mockwebserver)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// mock-provider runs as a separate OS process (its built boot jar), so the
// adapters reach it over HTTP exactly as they reach a real provider.
fun Test.againstTheMockProviderJar() {
    val mockProviderJar = project(":mock-provider").tasks.named<Jar>("bootJar").flatMap { it.archiveFile }
    inputs.file(mockProviderJar).withPropertyName("mockProviderJar").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dmock.provider.jar=${mockProviderJar.get().asFile.absolutePath}")
    })
}

tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("live") }
    againstTheMockProviderJar()
    // The harness tests keep the workflow, its summary script and the guide
    // in step with the provider catalogue, so those files are inputs.
    inputs.files(
        rootProject.file("../.github/workflows/live-providers.yml"),
        rootProject.file("../.github/scripts/live-summary.sh"),
        rootProject.file("../.github/scripts/ollama-gateway-e2e.sh"),
        rootProject.file("../docs/guides/live-verification.md"),
        rootProject.file("../docs/guides/providers.md"),
    ).withPropertyName("liveVerificationFiles").withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.register<Test>("liveTest") {
    description = "Verifies the provider adapters against the real provider APIs (AETHER_LIVE_* credentials), " +
        "or against mock-provider with AETHER_LIVE_DRY_RUN=1. Not part of check or build."
    group = "verification"
    val testSourceSet = project.extensions.getByType<JavaPluginExtension>().sourceSets["test"]
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform { includeTags("live") }
    againstTheMockProviderJar()
    // A provider API can change between two runs of an unchanged build.
    doNotTrackState("Talks to external provider APIs, so it must run every time it is asked to.")
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}
