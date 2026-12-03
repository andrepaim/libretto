// The app's logic that needs no Android: reading and validating a prepared edition, and the
// position rules of docs/position-rules.md. Plain Kotlin on the JVM, so it is tested on a desktop
// and ships inside the app unchanged.
plugins {
    kotlin("jvm")
}

group = "libretto"
version = "0.1.0"

kotlin { jvmToolchain(17) }

dependencies {
    // Rule N1's words, with the importer's own Unicode tables, for the quote kept with a text
    // place (position-rules.md, confirm 1): the same words on a desktop and on every Android.
    implementation(project(":importer"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Shared fixtures in testdata/ are read in place, never copied.
    systemProperty("libretto.repoRoot", rootProject.projectDir.absolutePath)
    // LIBRETTO_BENCH_XINT=1: run the tests in the JVM's interpreter only, a stand-in on the desktop
    // for an Android build that is not compiled ahead of time (a debuggable one), for the benchmarks.
    if (System.getenv("LIBRETTO_BENCH_XINT") == "1") jvmArgs("-Xint")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
