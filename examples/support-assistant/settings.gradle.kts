pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "support-assistant"

dependencyResolutionManagement {
    repositories {
        mavenLocal {
            content {
                includeGroup("io.github.ashish-codejourney")
            }
        }
        mavenCentral()
    }
}
