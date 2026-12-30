pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// Lets Gradle download a JDK it needs and cannot find locally: 25 for
// the build, 21 for the starter's testJava21 run (ADR-033).
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "aether-gateway"

include(
    "gateway-core",
    "gateway-router",
    "gateway-proxy",
    "gateway-providers",
    "gateway-cache",
    "gateway-quota",
    "gateway-registry",
    "gateway-observability",
    "gateway-sqlite",
    "gateway-admin",
    "gateway-bench",
    "mock-provider",
    "gateway-acceptance-tests",
    "gateway-live-tests",
    "gateway-cli",
    "aether-spring-boot-starter",
    "aether-testkit",
    "aether-spring-ai",
    "aether-testkit-spring",
)

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
