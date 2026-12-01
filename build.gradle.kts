// Plugin versions follow DistillPod 0.39.0-alpha.1 (commit 8b204f7), which builds with the same
// Kotlin 2.1.10: Android Gradle Plugin 8.9.1 and the Compose compiler plugin of the Kotlin release.
plugins {
    kotlin("jvm") version "2.1.10" apply false
    kotlin("android") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
    id("com.android.application") version "8.9.1" apply false
}
