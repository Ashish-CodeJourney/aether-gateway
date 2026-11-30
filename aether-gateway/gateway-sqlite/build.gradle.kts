// ADR-010 addendum: durable lite mode. One embedded SQLite file shared
// by every lite adapter, opened in WAL mode with versioned migrations.
// Plain JDBC only; no Spring, so the adapters stay framework-free.

dependencies {
    api("org.xerial:sqlite-jdbc")

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
