package io.github.andrepaim.libretto

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The catalog's and the shelf's screens in the whole app, over fake/'s made-up catalog and shelf:
 * search with its labels, chips, sheet and no-result state, the query and the list kept after a
 * visit to a work; Home's shelves and See all; the work page's recordings, Add and Play; the
 * player and Continue card of an audio-only recording; My books' storage and Delete audio; and
 * switching to another recording of the work. Waits are long: the emulator these run on is slow.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LibraryScreensTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val wait = 20_000L

    /**
     * With [real], the app's own shelf over the recordings below the screens and the made-up catalog
     * with the pack's recording in it, as the app has them: what is opened plays in the app's player.
     * Otherwise fake/'s made-up shelf ([seeded] with every state My books shows), which plays nothing.
     */
    private fun launch(seeded: Boolean = true, real: Boolean = false, body: (ActivityScenario<MainActivity>) -> Unit) {
        // Searches answer after 0.3 s and a part downloads in 1.5 s, so each state is seen.
        if (real) TestContainers.install(TestContainers.tinyPack)
        else TestContainers.install(TestContainers.tinyPack, catalog = { _, s -> FakeCatalog(s, searchDelayMs = 300) }, library = { _, s -> FakeLibrary(s, seeded = seeded) })
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntilAtLeastOneExists(hasTestTag("home"), wait)
            body(scenario)
        }
    }

    private fun ActivityScenario<MainActivity>.pressBack() = onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), wait)

    private fun waitForTag(tag: String) = compose.waitUntilAtLeastOneExists(hasTestTag(tag), wait)

    private fun search(words: String) {
        compose.onNodeWithTag("nav-Search").performClick()
        waitForTag("search-field")
        compose.onNodeWithTag("search-field").performTextInput(words)
    }

    @Test fun searchShowsWorksWithTheirLabelsAndKeepsTheQueryAfterAVisitToAWork() = launch { scenario ->
        search("dostoevsky")
        waitForTag("result-w-underground")
        compose.onNodeWithText("Dostoevsky · 2 recordings · from 1 h 24 min").assertIsDisplayed()
        compose.onNodeWithTag("result-w-crime").performClick()
        waitForTag("work")
        compose.onNodeWithText("Recordings · 2").performScrollTo().assertIsDisplayed()
        scenario.pressBack()
        waitForTag("search")
        compose.onNodeWithText("dostoevsky").assertIsDisplayed()
        compose.onNodeWithTag("result-w-crime").assertIsDisplayed()
    }

    @Test fun aChipAndTheSheetFilterAndNothingFoundIsSaid() = launch {
        search("espronceda")
        waitForTag("no-results")
        // The field's clear button: an icon, named for TalkBack.
        compose.onNode(hasContentDescription("Clear")).performClick()
        waitForTag("search-empty")
        compose.onNodeWithTag("chip-filters").performClick()
        waitForTag("filter-sheet")
        compose.onNodeWithText("German").performClick()
        waitFor("Show 3 results")
        compose.onNodeWithTag("apply-filters").performScrollTo().performClick()
        waitForTag("result-w-verwandlung")
        compose.onNodeWithText("Filters · 1").assertIsDisplayed()
        compose.onNode(hasText("German") and isSelected()).assertIsDisplayed()
    }

    @Test fun exploreShowsBooksAndOpensTheFullCatalog() = launch {
        val homeList = hasScrollToIndexAction() and hasAnyAncestor(hasScrollToIndexAction()).not()
        val books = hasTestTag("shelf-items-POPULAR")
        compose.onNode(homeList).performScrollToNode(books)
        val preview = hasTestTag("tile-w-pride") and hasAnyAncestor(books) and hasClickAction()
        compose.onNode(preview).assertIsDisplayed()

        val seeAll = hasContentDescription("See all: Explore audiobooks")
        compose.onNode(homeList).performScrollToNode(seeAll)
        compose.onNode(seeAll).performClick()
        waitForTag("result-w-pride")
    }

    @Test fun aShelfsSeeAllOpensItsSearch() = launch {
        compose.onNodeWithTag("home").assertIsDisplayed()
        // More shelves can push this item outside the composed portion of the Home list.
        val homeList = hasScrollToIndexAction() and hasAnyAncestor(hasScrollToIndexAction()).not()
        val seeAll = hasContentDescription("See all: Short reads under 2 hours")
        compose.onNode(homeList).performScrollToNode(seeAll)
        compose.onNode(seeAll).assertIsDisplayed().performClick()
        waitForTag("search")
        compose.onNode(hasText("Under 2 h") and isSelected()).assertIsDisplayed()
        waitForTag("result-w-crocodile")
    }

    @Test fun anAudioOnlyRecordingPlaysWithoutReadAlongOrTheCompanionAndSaysWhy() = launch(real = true) { scenario ->
        search("white nights")
        waitForTag("result-w-white-nights")
        compose.onNodeWithTag("result-w-white-nights").performClick()
        waitForTag("work")
        // A recording's row merges its labels into one node for TalkBack: they are found in the unmerged tree.
        compose.waitUntil(wait) { compose.onAllNodesWithTag("label-AUDIO_ONLY", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("label-TRANSCRIPT", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("label-TEXT_AVAILABLE", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Listening only: no text or transcript yet.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Add to My books").performScrollTo().performClick()
        waitFor("Remove from My books")
        compose.onNodeWithTag("work-primary").performScrollTo().performClick()
        waitForTag("player")
        waitForTag("no-read-along")
        // Nothing follows the voice yet: the player says a transcript can, and offers to make one.
        compose.onNodeWithText("No text follows this voice. A transcript can: it is made on this phone from the audio.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("player-make-transcript").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Read along").assertCountEquals(0)
        compose.onAllNodesWithTag("companion-spark").assertCountEquals(0)
        // It is the app's own player: the made-up recording is open in it (its title in the top bar and under the cover).
        compose.onAllNodesWithText("White Nights").onFirst().assertExists()
        // The whole book's progress line is there for any recording.
        compose.onNode(hasText("Whole book", substring = true)).assertExists()
        scenario.pressBack()
        waitForTag("work")
        scenario.pressBack()
        waitForTag("search")
    }

    @Test fun myBooksSortsTheShelfAndDeletingTheAudioGivesTheSpaceBack() = launch {
        compose.onNodeWithTag("nav-MyBooks").performClick()
        waitForTag("my-books")
        compose.onNodeWithText("Listening: Reader D · Letter 2 · 4:10").assertExists()
        compose.onNodeWithTag("tab-DOWNLOADED").performClick()
        waitForTag("storage")
        compose.onNode(hasText("Downloaded audio:", substring = true)).assertIsDisplayed()
        val carol = FakeCatalog.WORKS.first { it.id == "w-christmas-carol" }.recordings[0].id
        compose.onNodeWithTag("shelf-row-$carol").assertIsDisplayed()
        compose.onAllNodesWithText("Delete audio").onFirst().performClick()
        waitFor("Delete the audio")
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(wait) { compose.onAllNodesWithTag("shelf-row-$carol").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("tab-FINISHED").performClick()
        waitFor("Reader P · finished")
    }

    @Test fun anEmptyShelfSaysWhereBooksComeFrom() = launch(seeded = false) {
        compose.onNodeWithTag("nav-MyBooks").performClick()
        waitForTag("my-books-empty")
    }

    @Test fun switchingToARecordingWithoutTimingsAsksWhereItStarts() = launch(real = true) { scenario ->
        search("alice")
        waitForTag("result-w-alice")
        compose.onNodeWithTag("result-w-alice").performClick()
        waitForTag("work")
        compose.onNodeWithTag("work-primary").performClick()
        waitForTag("player")
        compose.onNodeWithTag("player-more").performClick()
        compose.onNodeWithTag("menu-switch").performClick()
        waitForTag("switch-sheet")
        compose.onNodeWithText("Reader A · now playing").assertIsDisplayed()
        compose.onNodeWithText("Reader B").performScrollTo().performClick()
        waitForTag("start-chooser")
        compose.onNodeWithText("Where should Reader B start?").assertIsDisplayed()
        compose.onNodeWithText("Part 2 · Chapter 2: The Pool of Tears").performScrollTo().performClick()
        compose.waitUntil(wait) { compose.onAllNodesWithTag("start-chooser").fetchSemanticsNodes().isEmpty() }
        waitFor("read by Reader B")
        compose.onNodeWithText("Chapter 2: The Pool of Tears").assertIsDisplayed()
        // The labels are Reader B's own on this phone: no prepared edition, audio only.
        compose.onAllNodesWithTag("label-AUDIO_ONLY").onFirst().assertExists()
        scenario.pressBack()
        waitForTag("work")
        compose.onNodeWithTag("work-place").assertExists()
        assertEquals(1, compose.onAllNodes(hasText("Reader B · Chapter 2", substring = true)).fetchSemanticsNodes().size)
    }

    @Test fun theBottomBarSaysWhichTabIsOpen() = launch { scenario ->
        compose.onNodeWithTag("nav-Home").assertIsSelected()
        compose.onNodeWithTag("nav-Search").performClick()
        waitForTag("search")
        compose.onNodeWithTag("nav-Search").assertIsSelected()
        scenario.pressBack()
        waitForTag("home")
        compose.onNodeWithTag("nav-Home").assertIsSelected()
        assertEquals("one tab is selected", 1, compose.onAllNodes(hasTestTag("nav-bar")).fetchSemanticsNodes().size)
    }
}
