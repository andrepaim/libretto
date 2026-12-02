package io.github.andrepaim.libretto

import android.graphics.Bitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Not a check: walks through every screen and saves a screenshot of each, for comparing with the
 * mockups by eye. Runs only when asked, with the instrumentation argument `screenshots=<name>`;
 * the pictures land in the app's external files folder, `screens/<name>-<screen>.png`. It uses the
 * pack the app was built with when there is one, otherwise the tiny test pack.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ScreenshotTour {
    @get:Rule val compose = createEmptyComposeRule()

    private val name: String? = InstrumentationRegistry.getArguments().getString("screenshots")

    private fun shoot(screen: String) {
        compose.waitForIdle()
        Thread.sleep(600) // let the fade between screens finish
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: error("no screenshot")
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }
        File(folder, "$name-$screen.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val pack get() = if (TestContainers.bundledPack.list().any { it.endsWith(".edition-pack.json") }) TestContainers.bundledPack else TestContainers.tinyPack

    /** Generous: on an emulator without hardware acceleration the real pack takes half a minute to read. */
    private val WAIT = 180_000L

    @Test fun tour() {
        assumeTrue("pass -e screenshots <name> to take screenshots", name != null)

        TestContainers.install(TestContainers.noPack)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText("No book is installed"), WAIT)
            shoot("home-nobook")
        }

        TestContainers.install(pack)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasTestTag("tile-w-crocodile"), WAIT)
            shoot("home-first")
        }

        TestContainers.install(pack, TestContainers.place(), downloadStepMs = 1_500)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasTestTag("mini-player"), WAIT)
            shoot("home")
            compose.onNodeWithTag("tile-w-crocodile").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("work"), WAIT)
            shoot("book")
            compose.onAllNodesWithText("Download").onFirst().performClick()
            compose.waitUntilAtLeastOneExists(hasText("Downloading part 2", substring = true), WAIT)
            shoot("book-downloading")
            compose.waitUntilAtLeastOneExists(hasText("On this phone", substring = true), WAIT)
            shoot("book-downloaded")
            compose.onNodeWithTag("work-primary").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), WAIT)
            shoot("player")
            compose.onNodeWithText("Read along").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("reader"), WAIT)
            shoot("reader")
        }
    }
}
