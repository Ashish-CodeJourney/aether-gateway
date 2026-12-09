val cliVersion: String = providers.gradleProperty("releaseVersion").filter { it.isNotBlank() }
    .orElse(providers.environmentVariable("GITHUB_REF_NAME")
        .filter { it.startsWith("v") }
        .map { it.removePrefix("v") })
    .getOrElse("0.0.0-SNAPSHOT")

val generateVersionResource = tasks.register("generateVersionResource") {
    val outputDir = layout.buildDirectory.dir("generated/resources/version")
    inputs.property("cliVersion", cliVersion)
    outputs.dir(outputDir)
    doLast {
        val file = outputDir.get().file("com/aether/cli/version.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("version=$cliVersion\n")
    }
}

sourceSets["main"].resources.srcDir(generateVersionResource)

tasks.test {
    inputs.property("cliVersion", cliVersion)
    systemProperty("aether.buildVersion", cliVersion)
}

dependencies {
    implementation("info.picocli:picocli:4.7.7")
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(project(":gateway-core"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val fatJar = tasks.register<Jar>("fatJar") {
    group = "build"
    description = "Self-contained runnable jar for the aether CLI."
    archiveFileName.set("aether-cli.jar")
    manifest { attributes("Main-Class" to "com.aether.cli.Main") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets["main"].output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/*/module-info.class", "module-info.class")
    }
}

tasks.named("assemble") { dependsOn(fatJar) }
