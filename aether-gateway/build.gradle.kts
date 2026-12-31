import java.io.DataInputStream
import java.util.zip.ZipFile

plugins {
    id("java")
    alias(libs.plugins.springDependencyManagement) apply false
    alias(libs.plugins.mavenPublish) apply false
}

allprojects {
    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "io.spring.dependency-management")
    apply(plugin = "jacoco")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    configure<io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension> {
        imports {
            mavenBom("org.springframework.boot:spring-boot-dependencies:4.1.0")
            mavenBom("org.testcontainers:testcontainers-bom:2.0.5")
            mavenBom("org.springframework.ai:spring-ai-bom:2.0.0")
        }
        // Spring Boot 4.1.0's own BOM pins Netty 4.2.15.Final, which has
        // 3 real HIGH-severity CVEs Trivy catches in CI (an infinite-loop
        // DoS in Bzip2Decoder, CVE-2026-59901, plus two more in the HTTP
        // codecs) - all fixed in 4.2.16.Final. Overriding here rather
        // than waiting for Spring Boot's own BOM to catch up.
        dependencies {
            dependency("io.netty:netty-codec-compression:4.2.16.Final")
            dependency("io.netty:netty-codec-http:4.2.16.Final")
            dependency("io.netty:netty-codec-http3:4.2.16.Final")
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
        // Phase 09 (M6) experiment 3 loads a second, larger ONNX embedding
        // model (all-mpnet-base-v2, 768d) alongside the default MiniLM-L6 -
        // the JVM test worker's default heap is too small for both.
        maxHeapSize = "2g"
    }

    // ADR-009 / TESTING-STRATEGY.md: integration tests (Testcontainers,
    // real Postgres/Redis) live in their own source set, run as a
    // separate Gradle task from fast unit tests so CI can report and
    // gate on them distinctly.
    val sourceSets = the<JavaPluginExtension>().sourceSets
    val integrationTest = sourceSets.create("integrationTest") {
        java.srcDir("src/integrationTest/java")
        resources.srcDir("src/integrationTest/resources")
        compileClasspath += sourceSets["main"].output + sourceSets["test"].output
        runtimeClasspath += output + compileClasspath
    }

    configurations["integrationTestImplementation"].extendsFrom(configurations["testImplementation"])
    configurations["integrationTestRuntimeOnly"].extendsFrom(configurations["testRuntimeOnly"])

    tasks.register<Test>("integrationTest") {
        description = "Runs integration tests (Testcontainers, real infra)."
        group = "verification"
        testClassesDirs = integrationTest.output.classesDirs
        classpath = integrationTest.runtimeClasspath
        useJUnitPlatform()
        shouldRunAfter(tasks.named("test"))
    }

    tasks.named("check") {
        dependsOn(tasks.named("integrationTest"))
    }

    // AC9 (PRD 4.1): line coverage on core modules >= 75%. Merges unit
    // and integration test execution data, since a meaningful slice of
    // coverage (e.g. gateway-cache's real Postgres/pgvector paths) only
    // ever executes in the integrationTest source set.
    tasks.register<JacocoReport>("jacocoMergedReport") {
        dependsOn(tasks.named("test"), tasks.named("integrationTest"))
        executionData(fileTree(layout.buildDirectory.dir("jacoco")) { include("*.exec") })
        sourceSets(sourceSets["main"])
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }
}

// Maven Central: the Spring Boot starter, the TestKit and every module
// they pull in through project(...). The others (gateway-proxy, admin,
// cli, bench, mock-provider, acceptance tests, registry) are never
// published.
val publishedModules = mapOf(
    "aether-spring-boot-starter" to "Spring Boot starter for Aether Gateway: in-process LLM routing, failover and resilience.",
    "aether-testkit" to "Aether TestKit: deterministic in-process testing for Java AI applications, with a scripted mock LLM, failure simulation, a JUnit 5 extension and fluent assertions.",
    "aether-spring-ai" to "Spring AI ChatModel and EmbeddingModel backed by Aether Gateway's in-process routing: failover, circuit breakers and retries across every provider a route lists.",
    "aether-testkit-spring" to "Aether TestKit for Spring Boot tests: scripted mock providers behind an application's own routing file, and recorded Spring AI ChatModel calls replayed without a key or a network.",
    "gateway-core" to "core",
    "gateway-router" to "router",
    "gateway-providers" to "providers",
    "gateway-cache" to "cache",
    "gateway-quota" to "quota",
    "gateway-observability" to "observability",
    "gateway-sqlite" to "sqlite",
)

// ADR-033: what goes to Maven Central is loaded by other people's
// applications, so every module in publishedModules targets Java 21
// while the server apps stay on the Java 25 toolchain. A module added to
// publishedModules gets this with no further configuration.
val libraryJavaVersion = 21

// Published modules whose tests are also compiled for Java 21 and run a
// second time on a Java 21 runtime (testJava21). Only possible where the
// tests depend on nothing but other published modules.
val modulesTestedOnLibraryJava = setOf("aether-spring-boot-starter", "aether-testkit", "aether-spring-ai", "aether-testkit-spring")

abstract class VerifyClassFileVersion : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val publishedJars: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val runtimeDependencies: ConfigurableFileCollection

    @get:Input
    abstract val javaVersion: Property<Int>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val expectedMajor = javaVersion.get() + 44
        val wrongInPublished = publishedJars.files.flatMap { jar ->
            classFileMajors(jar).filter { (_, major) -> major != expectedMajor }
        }
        // Multi-release jars keep classes for newer runtimes under
        // META-INF/versions; a Java 21 runtime never loads those.
        val tooNewInDependencies = runtimeDependencies.files.flatMap { jar ->
            classFileMajors(jar).filter { (name, major) -> major > expectedMajor && "!/META-INF/versions/" !in name }
        }
        val problems = wrongInPublished.map { (name, major) -> "$name is class-file major version $major, expected $expectedMajor" } +
            tooNewInDependencies.map { (name, major) -> "$name is class-file major version $major, newer than $expectedMajor" }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Published libraries must run on Java ${javaVersion.get()} (ADR-033):\n" +
                    problems.take(20).joinToString("\n") { "  $it" } +
                    if (problems.size > 20) "\n  ... and ${problems.size - 20} more" else ""
            )
        }
        report.get().asFile.writeText(
            "Java ${javaVersion.get()} (class-file major version $expectedMajor): " +
                "${publishedJars.files.joinToString { it.name }}\n"
        )
    }

    private fun classFileMajors(jar: File): List<Pair<String, Int>> = ZipFile(jar).use { zip ->
        zip.entries().asSequence()
            .filter { it.name.endsWith(".class") }
            .map { entry ->
                val major = DataInputStream(zip.getInputStream(entry)).use { input ->
                    input.skipBytes(6)
                    input.readUnsignedShort()
                }
                "${jar.name}!/${entry.name}" to major
            }
            .toList()
    }
}

publishedModules.keys.forEach { moduleName ->
    project(":$moduleName") {
        val compiledForLibraryJava = if (moduleName in modulesTestedOnLibraryJava) setOf("compileJava", "compileTestJava") else setOf("compileJava")
        tasks.withType<JavaCompile>().matching { it.name in compiledForLibraryJava }.configureEach {
            options.release.set(libraryJavaVersion)
        }

        val verifyJava21Bytecode = tasks.register<VerifyClassFileVersion>("verifyJava${libraryJavaVersion}Bytecode") {
            description = "Fails unless every class in the published jar is Java $libraryJavaVersion bytecode and no runtime dependency needs a newer Java."
            group = "verification"
            publishedJars.from(tasks.named("jar"))
            runtimeDependencies.from(configurations.named("runtimeClasspath").map { classpath ->
                classpath.incoming.artifactView {
                    componentFilter { it !is ProjectComponentIdentifier }
                }.files
            })
            javaVersion.set(libraryJavaVersion)
            report.set(layout.buildDirectory.file("reports/java$libraryJavaVersion-bytecode.txt"))
        }
        tasks.named("check") {
            dependsOn(verifyJava21Bytecode)
        }
        tasks.withType<AbstractPublishToMaven>().configureEach {
            dependsOn(verifyJava21Bytecode)
        }

        if (moduleName in modulesTestedOnLibraryJava) {
            val testSourceSet = the<JavaPluginExtension>().sourceSets["test"]
            val libraryJavaLauncher = the<JavaToolchainService>().launcherFor {
                languageVersion.set(JavaLanguageVersion.of(libraryJavaVersion))
            }
            val testOnLibraryJava = tasks.register<Test>("testJava$libraryJavaVersion") {
                description = "Runs the unit tests on a Java $libraryJavaVersion runtime."
                group = "verification"
                testClassesDirs = testSourceSet.output.classesDirs
                classpath = testSourceSet.runtimeClasspath
                javaLauncher.set(libraryJavaLauncher)
                // Coverage is measured once, by the Java 25 run.
                extensions.configure<JacocoTaskExtension> { isEnabled = false }
                shouldRunAfter(tasks.named("test"))
            }
            tasks.named("check") {
                dependsOn(testOnLibraryJava)
            }
        }
    }
}

val releaseVersion: String = providers.gradleProperty("releaseVersion")
    .orElse(providers.environmentVariable("GITHUB_REF_NAME")
        .filter { it.matches(Regex("v\\d+\\.\\d+\\.\\d+.*")) }
        .map { it.removePrefix("v") })
    .getOrElse("0.0.0-SNAPSHOT")

// Central rejects an artifact whose dependencies are missing, so fail any
// build where the starter or the TestKit reaches a project module that is
// not published.
val publishedEntryPoints = listOf("aether-spring-boot-starter", "aether-testkit", "aether-spring-ai", "aether-testkit-spring")

// ADR-035: the TestKit is a test library. No other module may depend on it
// outside its test scope, so it can never reach a production classpath or
// a published POM.
val testOnlyModules = setOf(":aether-testkit", ":aether-testkit-spring")
val productionScopes = setOf("api", "implementation", "runtimeOnly", "compileOnly", "compileOnlyApi")

gradle.projectsEvaluated {
    fun directProjectDeps(path: String): Set<String> = project(path).configurations
        .filter { it.name in productionScopes }
        .flatMap { it.dependencies.withType<ProjectDependency>() }
        .map { it.path }
        .toSet()

    fun projectDeps(path: String, seen: Set<String>): Set<String> {
        val deps = directProjectDeps(path).filterNot { it in seen }.toSet()
        return deps.fold(seen + deps) { acc, dep -> projectDeps(dep, acc) }
    }
    publishedEntryPoints.forEach { entryPoint ->
        val required = projectDeps(":$entryPoint", emptySet()).map { it.removePrefix(":") }.toSet()
        val missing = required - publishedModules.keys
        check(missing.isEmpty()) { "$entryPoint depends on unpublished modules: $missing. Add them to publishedModules." }
    }
    subprojects.filterNot { it.path in testOnlyModules }.forEach { module ->
        val leaked = directProjectDeps(module.path).intersect(testOnlyModules)
        check(leaked.isEmpty()) {
            "${module.path} depends on $leaked outside its test scope. The TestKit is a test library (ADR-035): use testImplementation."
        }
    }
}

publishedModules.forEach { (moduleName, summary) ->
    project(":$moduleName") {
        apply(plugin = "com.vanniktech.maven.publish")
        version = releaseVersion

        tasks.withType<Javadoc>().configureEach {
            (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet")
            isFailOnError = false
            exclude("com/aether/gateway/testkit/internal/**")
            exclude("com/aether/gateway/quota/internal/**")
        }

        // Dependency versions come from the Spring Boot BOM via the
        // dependency-management plugin, so publish the resolved ones.
        configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                versionMapping {
                    allVariants { fromResolutionResult() }
                }
            }
        }

        val artifact = if (moduleName.startsWith("aether-")) moduleName else "aether-$moduleName"
        val pomDescription = when {
            moduleName.startsWith("aether-") -> summary
            moduleName == "gateway-core" -> "Core domain model and ports of Aether Gateway, used through aether-spring-boot-starter, aether-testkit, aether-testkit-spring and aether-spring-ai. The ports the TestKit exposes are a stable API (ADR-035)."
            else -> "Internal $summary module of aether-spring-boot-starter. Not a stable API: depend on the starter instead."
        }

        configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
            publishToMavenCentral(automaticRelease = true)
            if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                signAllPublications()
            }
            coordinates("io.github.ashish-codejourney", artifact, releaseVersion)
            pom {
                name.set(artifact)
                description.set(pomDescription)
                url.set("https://github.com/Ashish-CodeJourney/aether-gateway")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("Ashish-CodeJourney")
                        name.set("Ashish Vaghela")
                        url.set("https://github.com/Ashish-CodeJourney")
                    }
                }
                scm {
                    url.set("https://github.com/Ashish-CodeJourney/aether-gateway")
                    connection.set("scm:git:git://github.com/Ashish-CodeJourney/aether-gateway.git")
                    developerConnection.set("scm:git:ssh://git@github.com/Ashish-CodeJourney/aether-gateway.git")
                }
            }
        }
    }
}
