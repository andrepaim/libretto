// The text importer: a plain Kotlin/JVM library with no Android dependencies, so the same code
// can later ship inside the Android app. Only the Kotlin standard library is used at run time.
plugins {
    kotlin("jvm")
    application
}

group = "libretto"
version = "0.2.0"

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("libretto.importer.MainKt")
}

tasks.named<JavaExec>("run") {
    // Relative paths on the command line are resolved against the directory Gradle was started
    // from, not against importer/.
    workingDir = rootProject.projectDir
}

tasks.test {
    // The shared vectors in testdata/ are read in place, never copied.
    systemProperty("libretto.repoRoot", rootProject.projectDir.absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
