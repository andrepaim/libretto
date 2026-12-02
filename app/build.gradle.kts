// The Android app. Build setup adapted from DistillPod's app/build.gradle.kts at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): the same plugins, SDK levels, Java 17
// and library versions, without anything Libretto does not use yet.
import libretto.gradle.BundleCatalogTask
import libretto.gradle.BundleFilesTask
import libretto.gradle.BundlePackTask

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    // bundlePack: copies the prepared edition named by -PlibrettoPack or LIBRETTO_PACK into the assets.
    id("libretto.bundled-pack")
    // bundleCatalog: copies the published catalog named by -PlibrettoCatalog or LIBRETTO_CATALOG into the assets.
    id("libretto.bundled-catalog")
}

// The repository's licence and notices ship inside the app, copied from the one copy at the root.
val bundleLicences = tasks.register<BundleFilesTask>("bundleLicences") {
    files.from(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.md"))
    folder.set("licenses")
    outputDir.set(layout.buildDirectory.dir("generated/libretto/licence-assets"))
}

// The shared made-up catalogs of testdata/catalog/, as assets of the instrumented tests' own APK
// (test-catalog/one-file/catalog.json and test-catalog/prepared/catalog.json).
val testCatalogs = listOf("one-file", "prepared").map { shape ->
    tasks.register<BundleFilesTask>("bundleTestCatalog-$shape") {
        files.from(rootProject.file("testdata/catalog/$shape/catalog.json"))
        folder.set("test-catalog/$shape")
        outputDir.set(layout.buildDirectory.dir("generated/libretto/test-catalog-$shape"))
    }
}

android {
    namespace = "io.github.andrepaim.libretto"
    compileSdk = 36

    defaultConfig {
        // proposal.md section 12: the recommended ID; it becomes permanent only on Google Play.
        applicationId = "io.github.andrepaim.libretto"
        minSdk = 29
        targetSdk = 35
        versionCode = providers.gradleProperty("librettoVersionCode").get().toInt()
        versionName = providers.gradleProperty("librettoVersionName").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = false
        }
    }

    // The tiny pack written for the tests is also an asset of the instrumented tests' own APK.
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = false }
    packaging { resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1") }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(tasks.named<BundlePackTask>("bundlePack"), BundlePackTask::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(bundleLicences, BundleFilesTask::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(tasks.named<BundleCatalogTask>("bundleCatalog"), BundleCatalogTask::outputDir)
        for (t in testCatalogs) variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(t, BundleFilesTask::outputDir)
    }
}

tasks.withType<Test>().configureEach {
    // The theme test reads design/mockups/assets/tokens.css in place.
    systemProperty("libretto.repoRoot", rootProject.projectDir.absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

dependencies {
    implementation(project(":importer"))
    implementation(project(":core"))

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // The audio download (download/), with DistillPod's choices and versions: OkHttp for the
    // resumable transfer, WorkManager to run it in the background with its notification.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // A local HTTP server for the download tests; they never touch the network.
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Playback (the playback package): DistillPod's Media3 version. lifecycle-process tells the
    // player when the app goes to the background, one of the moments the place is saved (P4).
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    // The ChatGPT sign-in (ai/), DistillPod's version: checks the signature and claims of the
    // identity token against OpenAI's published keys before a connection is saved.
    implementation("com.nimbusds:nimbus-jose-jwt:10.0.1")
    // org.json is part of Android; the JVM tests of ai/ need a real copy (tests only, does not ship).
    testImplementation("org.json:json:20240303")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")

    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    // The same local HTTP server, for the streaming device tests (debug builds allow plain HTTP to
    // the loopback interface only, src/debug). Tests only; it does not ship.
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
