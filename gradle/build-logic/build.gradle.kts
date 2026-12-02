import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// The plugins `libretto.bundled-pack` and `libretto.bundled-catalog`: copy one prepared edition and
// a published catalog into the app's assets at build time (app/README.md).
// Plain Gradle API, no Android dependency, so they are tested with TestKit.
plugins {
    `java-gradle-plugin`
    kotlin("jvm") version "2.1.10"
}

kotlin {
    jvmToolchain(17)
    // Gradle 8.13 compiles build scripts with Kotlin 2.0; keep the metadata readable by it.
    compilerOptions {
        apiVersion.set(KotlinVersion.KOTLIN_2_0)
        languageVersion.set(KotlinVersion.KOTLIN_2_0)
    }
}

gradlePlugin {
    plugins {
        create("bundledPack") {
            id = "libretto.bundled-pack"
            implementationClass = "libretto.gradle.BundledPackPlugin"
        }
        create("bundledCatalog") {
            id = "libretto.bundled-catalog"
            implementationClass = "libretto.gradle.BundledCatalogPlugin"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation(gradleTestKit())
}

tasks.test {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
