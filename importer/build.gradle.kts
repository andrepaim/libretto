// The text importer: a plain Kotlin/JVM library with no Android dependencies, so the same code
// can later ship inside the Android app. Only the Kotlin standard library is used at run time.
plugins {
    kotlin("jvm")
    application
}

group = "libretto"
version = "0.3.0"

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
    // The real books of data/ include one of 626,000 words (Gutenberg 2760).
    maxHeapSize = "2g"
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// importer/scripts/android_compare.sh: the importer, its tests and every jar they need at run
// time, in one folder, to be turned into dex for an Android runtime.
val testJar = tasks.register<Jar>("testJar") {
    archiveClassifier.set("tests")
    from(sourceSets.test.get().output)
}

tasks.register<Sync>("androidCompareJars") {
    from(tasks.jar, testJar, configurations.testRuntimeClasspath)
    into(layout.buildDirectory.dir("android-compare/jars"))
}
