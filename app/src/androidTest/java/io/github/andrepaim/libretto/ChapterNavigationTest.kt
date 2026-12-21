package io.github.andrepaim.libretto

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.companion.Availability
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.ui.LibrettoApp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross-screen journeys with the tiny two-chapter edition, its verified file hashes and the
 * simulated player. The initial audio place is half a second into sentence 4. The two files
 * both start with a notice, so the reader's timed destinations differ from file starts.
 */
@RunWith(AndroidJUnit4::class)
class ChapterNavigationTest {
    @get:Rule val compose = createComposeRule()

    private val gateway = FakeGateway()
    private lateinit var app: DefaultAppContainer

    private fun show(companion: Boolean = false) {
        val place = TestContainers.place()
        app = TestContainers.install(
            TestContainers.tinyPack, place.copy(audio = place.audio!!.copy(ms = 44_500)),
            onPhone = TestContainers.tinyOnPhone, realCompanion = companion, gateway = gateway,
        )
        compose.setContent { LibrettoApp(app) }
        waitFor { app.player.state.value.loaded && app.books.rulesBook.value?.map != null }
    }

    private fun waitFor(condition: () -> Boolean) {
        // The files and the companion are loaded off the UI thread.
        compose.waitUntil(15_000) { compose.waitForIdle(); condition() }
    }

    private fun node(tag: String): SemanticsNodeInteraction {
        waitFor { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithTag(tag)
    }

    private fun click(tag: String) {
        val action = node(tag)
        if (!action.isDisplayed()) action.performScrollTo()
        action.assertIsDisplayed().performClick()
    }

    private fun openPlayer(companion: Boolean = false) {
        show(companion)
        node("mini-player").assertIsDisplayed()
        compose.onNode(hasAnyAncestor(hasTestTag("mini-player")) and hasText("The Lantern")).performClick()
        node("player-chapter").assertExists()
        assertPosition(0, false, 44_500)
    }

    private fun assertPosition(file: Int, playing: Boolean, ms: Long? = null) {
        compose.runOnIdle {
            val p = app.player.state.value
            assertEquals(file, p.fileIndex)
            assertEquals(playing, p.isPlaying)
            if (ms != null) assertEquals(ms, p.positionMs)
        }
    }

    @Test fun bookTimeIsGroupedWithTheBookAndFollowsUsIntoReadAlong() {
        openPlayer()
        // 150 s + 95 s, paused at 44.5 s. The chapter clock has a different end.
        val time = compose.onNodeWithText("3:20 left").performScrollTo().assertIsDisplayed()
        val chapter = node("player-chapter")
        assertTrue(time.fetchSemanticsNode().boundsInRoot.bottom <= chapter.fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("Read along").performScrollTo().performClick()
        node("dock").assertIsDisplayed()
        compose.onNodeWithText("3:20 left in book").assertIsDisplayed()
    }

    @Test fun nextPreviousAndTheChapterListPreservePauseAndUndoRestoresTheExactTime() {
        openPlayer()
        click("player-next-chapter")
        assertPosition(1, false)
        click("navigation-undo")
        assertPosition(0, false, 44_500)
        click("player-chapter")
        node("part-0").assertIsSelected()
        click("part-1")
        assertPosition(1, false)
        click("player-prev-chapter")
        assertPosition(0, false)
    }

    @Test fun chapterFromBookDetailsStartsTheSelectedAudio() {
        show()
        val outerList = hasScrollToIndexAction() and hasAnyAncestor(hasScrollToIndexAction()).not()
        compose.onNode(outerList).performScrollToNode(hasTestTag("tile-w-crocodile"))
        click("tile-w-crocodile")
        node("work-primary").assertExists()
        compose.onNode(outerList).performScrollToNode(hasTestTag("work-chapters"))
        click("work-chapters")
        node("work-chapters-sheet").assertIsDisplayed()
        click("work-chapter-1")
        node("player-chapter").assertExists()
        waitFor { app.player.state.value.isPlaying }
        assertPosition(1, true)
    }

    @Test fun readerCanBrowseWithoutChangingPlaybackOrExplicitlyPlayAndUndo() {
        openPlayer()
        compose.onNodeWithText("Read along").performScrollTo().performClick()
        node("reader-contents").assert(hasText("I"))
        click("reader-contents")
        click("reader-chapter-2")
        node("reader-contents").assert(hasText("II"))
        assertPosition(0, false, 44_500)
        click("reader-contents")
        click("reader-play-chapter-2")
        assertPosition(1, true, 15_000)
        node("chip").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        assertPosition(0, false, 44_500)
    }

    @Test fun phraseSearchFromThePlayerCanBrowseAndPlayAMatchInAnotherChapter() {
        openPlayer()
        click("player-search")
        node("reader-query").performTextInput("SPRING a traveller")
        click("reader-hit-7")
        node("block-5").assertIsDisplayed()
        assertPosition(0, false, 44_500)
        click("reader-search")
        node("reader-query").performTextReplacement("read the sign")
        click("reader-play-hit-8")
        assertPosition(1, true, 27_000)
    }

    /** Isolate the synthetic recording's file, including when the same tests run repeatedly. */
    private fun withBookmark(block: () -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "bookmarks/90001.json")
        val previous = file.takeIf { it.exists() }?.readBytes()
        if (previous != null) check(file.delete())
        try {
            openPlayer(companion = true)
            click("player-bookmarks")
            click("bookmark-add")
            node("bookmark-note").performTextInput("My private note")
            click("bookmark-save")
            node("bookmark-read").assertExists()
            block()
        } finally {
            if (previous == null) file.delete() else file.writeBytes(previous)
        }
    }

    @Test fun bookmarkReopensInTheReaderAndRestoresTheExactAudioTime() = withBookmark {
        click("bookmark-edit")
        node("bookmark-note").performTextReplacement("Read again")
        click("bookmark-save")
        waitFor { compose.onAllNodesWithTag("bookmark-note").fetchSemanticsNodes().isEmpty() }
        click("bookmark-read")
        node("block-3").assertIsDisplayed()
        assertPosition(0, false, 44_500)

        // Opening the sheet again reads from disk. Play must restore the half-second offset.
        compose.runOnIdle { app.player.seekTo(1, 22_000) }
        click("reader-bookmarks")
        node("bookmark-play").assertExists()
        compose.onNodeWithText("Read again").assertExists()
        click("bookmark-play")
        waitFor { app.player.state.value.isPlaying }
        assertPosition(0, true, 44_500)
        click("navigation-undo")
        assertPosition(1, false, 22_000)
        click("player-bookmarks")
        click("bookmark-remove")
        click("bookmark-remove-confirm")
        waitFor { compose.onAllNodesWithTag("bookmark-remove").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Read again").assertDoesNotExist()
    }

    @Test fun aBookmarkedPassageIsOnlySentOnRequestAndItsNoteStaysPrivate() = withBookmark {
        waitFor { app.companion.state.value.availability == Availability.ON }
        click("bookmark-ask")
        node("bookmark-passage").assert(hasText("burned a little brighter", substring = true))
        node("composer").assert(hasText("What does this passage mean?", substring = true))
        assertTrue(gateway.requests.isEmpty())
        click("send")
        // Earlier chapters can require recap requests before the actual question is sent.
        waitFor { app.companion.conversation.value.isNotEmpty() }
        val requests = gateway.requests.toList()
        val quoted = "What does this passage mean?\n\n“Each evening it burned a little brighter.”"
        assertTrue("The question includes the bookmarked passage", requests.any { quoted in it.input })
        for (request in requests) {
            val sent = request.input + request.instructions
            assertFalse("Nothing after the bookmark", "The children said it was listening" in sent)
            assertFalse("The note stays on this phone", "My private note" in sent)
        }
    }
}
