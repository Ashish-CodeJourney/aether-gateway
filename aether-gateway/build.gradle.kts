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
    "gateway-core" to "core",
    "gateway-router" to "router",
    "gateway-providers" to "providers",
    "gateway-cache" to "cache",
    "gateway-quota" to "quota",
    "gateway-observability" to "observability",
    "gateway-sqlite" to "sqlite",
)

val releaseVersion: String = providers.gradleProperty("releaseVersion")
    .orElse(providers.environmentVariable("GITHUB_REF_NAME")
        .filter { it.matches(Regex("v\\d+\\.\\d+\\.\\d+.*")) }
        .map { it.removePrefix("v") })
    .getOrElse("0.0.0-SNAPSHOT")

// Central rejects an artifact whose dependencies are missing, so fail any
// build where the starter or the TestKit reaches a project module that is
// not published.
val publishedEntryPoints = listOf("aether-spring-boot-starter", "aether-testkit")

// ADR-035: the TestKit is a test library. No other module may depend on it
// outside its test scope, so it can never reach a production classpath or
// a published POM.
val testOnlyModules = setOf(":aether-testkit")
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
            moduleName == "gateway-core" -> "Core domain model and ports of Aether Gateway, used through aether-spring-boot-starter and aether-testkit. The ports the TestKit exposes are a stable API (ADR-035)."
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
