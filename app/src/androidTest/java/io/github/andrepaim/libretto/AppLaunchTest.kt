package io.github.andrepaim.libretto

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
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
import io.github.andrepaim.libretto.data.PackFiles
import libretto.core.Checksums
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app starts, finds the book that came with it, and Home shows it; the way to its page (the work page) and back. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AppLaunchTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun homeShowsTheBook() {
        TestContainers.install(TestContainers.tinyPack)
        ActivityScenario.launch(MainActivity::class.java).use {
            // The made-up catalog lists the build's recording first under its work, on the read-along shelf.
            compose.waitUntilAtLeastOneExists(hasTestTag("tile-w-crocodile"), 10_000)
            compose.onNodeWithTag("home").assertIsDisplayed()
            compose.onAllNodesWithText("The Lantern").onFirst().assertIsDisplayed()
            compose.onAllNodesWithText("Read-along ready").onFirst().assertIsDisplayed()
        }
    }

    @Test fun withAPlaceHomeShowsTheContinueCardAndTheMiniPlayer() {
        // position-rules.md P1: the files are linked, so the audio place and the text place are one.
        TestContainers.install(TestContainers.tinyPack, TestContainers.place(), onPhone = TestContainers.tinyOnPhone)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText("Part 1 · 1:41"), 10_000)
            compose.onNodeWithText("Resume").assertIsDisplayed()
            compose.onNodeWithTag("mini-player").assertIsDisplayed()
        }
    }

    @Test fun beforeTheDownloadTheContinueCardShowsBothPlaces() {
        // P2: nothing is on the phone, so the two places cannot be converted; listening was set last.
        TestContainers.install(TestContainers.tinyPack, TestContainers.place())
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText("Listening: Part 1 · 1:41"), 10_000)
            // There is also a section heading with these words. Check the actual listening action.
            compose.onNode(hasText("Continue listening") and hasClickAction()).assertIsDisplayed()
            compose.onNodeWithText("Continue reading").assertIsDisplayed()
        }
    }

    @Test fun withoutAPackHomeSaysSoPlainly() {
        TestContainers.install(TestContainers.noPack)
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText("No book is installed"), 10_000)
        }
    }

    @Test fun characterNamesRespectTheReaderSettingAndNormalSentenceTaps() {
        // Replace a sentence with the same number of words and characters, preserving the tiny pack’s offsets.
        val files = object : PackFiles {
            override fun list() = TestContainers.tinyPack.list()
            override fun read(name: String): String? {
                val original = TestContainers.tinyPack.read(name) ?: return null
                if (!name.endsWith(".edition-pack.json")) return original
                val pack = JSONObject(original.replace("The lantern hung by the door.", "Mia Reed smiled at the guard."))
                val text = pack.getJSONObject("text")
                val hash = Checksums.sha256Hex(text.getString("text").toByteArray())
                text.put("text_sha256", hash).put("included_sha256", hash)
                return pack.toString()
            }
        }
        val app = TestContainers.install(files, TestContainers.place(withText = false), onPhone = TestContainers.tinyOnPhone)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntilAtLeastOneExists(hasText("Resume"), 10_000)
            compose.onNodeWithText("Resume").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            compose.onNodeWithText("Read along").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("block-2"), 5_000)
            val block = compose.onNodeWithTag("block-2")
            fun linked() = block.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
                ?.any { it.label == "Who is Mia Reed?" } == true
            compose.waitUntil(5_000) { linked() }
            val layouts = mutableListOf<TextLayoutResult>()
            block.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            val name = layouts.single().getBoundingBox(5).center
            val before = app.player.state.value.positionMs
            block.performTouchInput { click(name) }
            compose.waitUntilAtLeastOneExists(hasTestTag("character-card"), 5_000)
            compose.onNodeWithText("Mia Reed").assertExists()
            assertEquals(before, app.player.state.value.positionMs)
            compose.onNodeWithTag("character-close").performClick()
            scenario.onActivity { app.settings.setHighlightCharacters(false) }
            compose.waitUntil(5_000) { !linked() }
            block.performTouchInput { click(name) }
            compose.waitUntil(5_000) { app.player.state.value.positionMs == 32_000L }
            compose.onNodeWithTag("character-card").assertDoesNotExist()
        }
    }

    @Test fun theReaderKeepsTheScreenOnOnlyWhilePlaying() {
        val container = TestContainers.install(TestContainers.tinyPack, TestContainers.place(), onPhone = TestContainers.tinyOnPhone)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun checkScreen(expected: Boolean) {
                compose.waitForIdle()
                scenario.onActivity { assertEquals(expected, it.keepsScreenOn()) }
            }

            compose.waitUntilAtLeastOneExists(hasText("Resume"), 10_000)
            compose.onNodeWithText("Resume").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            checkScreen(false)
            compose.onNodeWithText("Read along").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("block-3"), 5_000)
            checkScreen(true)
            scenario.onActivity { container.player.pause() }
            checkScreen(false)
            scenario.onActivity { container.player.play() }
            checkScreen(true)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            checkScreen(false)
        }
    }

    @Test fun theWorkPagePlayerAndReaderAndBackAgain() {
        TestContainers.install(TestContainers.tinyPack)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Back as the system sends it: through the activity's dispatcher, as a gesture would.
            fun pressBack() = scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntilAtLeastOneExists(hasTestTag("tile-w-crocodile"), 10_000)
            compose.onNodeWithTag("tile-w-crocodile").performClick()
            // One book page: the build's recording with its download and Read, audio-only recordings beside it.
            compose.waitUntilAtLeastOneExists(hasTestTag("recording-90001"), 5_000)
            compose.onNodeWithTag("work-read").assertIsDisplayed()
            compose.onAllNodesWithText("Download").onFirst().performClick()
            compose.waitUntilAtLeastOneExists(hasText("On this phone · 2.0 MB"), 10_000)
            compose.onNodeWithTag("work-primary").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            compose.onNodeWithText("Read along").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("reader"), 5_000)
            compose.onAllNodesWithText("I").onFirst().assertIsDisplayed()
            pressBack()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            pressBack()
            compose.waitUntilAtLeastOneExists(hasTestTag("work"), 5_000)
            pressBack()
            compose.waitUntilAtLeastOneExists(hasTestTag("home"), 5_000)
            // The player was started from the work page, so Home now has its mini player.
            compose.onNodeWithTag("mini-player").assertIsDisplayed()
        }
    }

    /**
     * While the book plays the Continue card offers Pause, not Resume, and Pause gives Resume back.
     * It needs a stored place: without one there is no card (P3), and the stand-in player of these
     * tests stores nothing at Play.
     */
    @Test fun theContinueCardOffersPauseWhileTheBookPlays() {
        TestContainers.install(TestContainers.tinyPack, TestContainers.place(), onPhone = TestContainers.tinyOnPhone)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntilAtLeastOneExists(hasText("Part 1 · 1:41"), 10_000)
            compose.onNodeWithText("Resume").performClick()
            compose.waitUntilAtLeastOneExists(hasTestTag("player"), 5_000)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntilAtLeastOneExists(hasTestTag("home"), 5_000)
            compose.waitUntilAtLeastOneExists(hasText("Pause"), 5_000)
            compose.onAllNodesWithText("Resume").assertCountEquals(0)
            compose.onNodeWithText("Pause").performClick()
            compose.waitUntilAtLeastOneExists(hasText("Resume"), 5_000)
        }
    }
}
