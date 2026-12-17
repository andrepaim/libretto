package io.github.andrepaim.libretto

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.reader.Playhead
import io.github.andrepaim.libretto.ui.reader.LitSentenceKey
import io.github.andrepaim.libretto.ui.reader.ReaderActions
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.reader.ReaderViewport
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import libretto.core.AudioPlace
import libretto.core.LocalFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * The reader on the tiny pack (src/test/resources/pack/), with its files linked: the lit sentence
 * is drawn and moves on with the clock, a tap asks the player to seek to the sentence's stored
 * start, and at the largest font no line of the book is cut. Part 1 has sentences 0 to 5 at
 * 20–25 s, 26–31 s, … 50–55 s; block 3 holds sentences 4 and 5.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReaderTest {
    @get:Rule val compose = createComposeRule()

    /** The fake player, with the commands it was given written down. */
    class RecordingPlayer(private val fake: FakePlayer = FakePlayer()) : Player by fake {
        val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun play() { commands += "play"; fake.play() }
        override fun seekTo(fileIndex: Int, positionMs: Long) { commands += "seek $fileIndex $positionMs"; fake.seekTo(fileIndex, positionMs) }
        override fun load(files: List<AudioFile>, start: AudioPlace?) = fake.load(files, start)
    }

    private class Rig(onPhone: List<LocalFile?>) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val books = BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(TestContainers.tinyPack, Dispatchers.IO), SimulatedDownloads(scope, onPhone = onPhone), scope)
        val player = RecordingPlayer()
        val vm = ReaderViewModel(books, player, InMemoryPositionStore())
    }

    private fun rig(
        ms: Long,
        fontScale: Float? = null,
        dark: Boolean = false,
        playing: Boolean = false,
        speed: Float = 1f,
        settings: io.github.andrepaim.libretto.data.Settings = io.github.andrepaim.libretto.fake.InMemorySettings(),
        opened: MutableList<String> = mutableListOf(),
    ): Rig {
        val r = Rig(TestContainers.tinyOnPhone)
        compose.waitUntil(10_000) { (r.vm.state.value as? ReaderUiState.Ready)?.text != null }
        val installed = (r.books.book.value as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        r.player.load(installed.files, AudioPlace(installed.recording, 0, installed.files[0].sha1, ms))
        r.player.setSpeed(speed)
        if (playing) r.player.play()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                LibrettoTheme(dark = dark) {
                    ReaderScreen(
                        r.vm.state.collectAsState().value, r.vm.lit.collectAsState(), r.vm, onBack = {}, settings = settings,
                        onOpenPlayer = { opened += "player" }, onOpenBook = { opened += "book" },
                    )
                }
            }
        }
        compose.waitForIdle()
        return r
    }

    private fun litIs(sentence: Int) = SemanticsMatcher.expectValue(LitSentenceKey, sentence)

    private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action(results)
        return results.firstOrNull()
    }

    @Test fun theLitSentenceIsDrawnAndChangesWithTheVoice() {
        val r = rig(ms = 21_000)
        compose.onNode(litIs(0)).assertIsDisplayed()
        // A seek: the new sentence is lit at once.
        r.player.seekTo(0, 44_500)
        compose.waitUntilAtLeastOneExists(litIs(4), 2_000)
        compose.onNode(litIs(4)).assertIsDisplayed()
        // Playing from 49.5 s, with no further report from the player: sentence 5 lights at 50 s.
        r.player.seekTo(0, 49_500)
        r.player.play()
        compose.waitUntilAtLeastOneExists(litIs(5), 3_000)
        compose.onNode(litIs(5)).assertIsDisplayed()
    }

    @Test fun aTapOnASentenceAsksThePlayerToSeekToItsStart() {
        val r = rig(ms = 21_000)
        val node = compose.onNodeWithTag("block-3")
        val layout = layoutOf(node.fetchSemanticsNode())!!
        // Sentence 5 ("The children said it was listening.") starts at offset 42 of block 3.
        val box = layout.getBoundingBox(46)
        r.player.commands.clear()
        node.performTouchInput { click(box.center) }
        compose.waitForIdle()
        assertEquals(listOf("seek 0 50000", "play"), r.player.commands.toList())
    }

    @Test fun atTheLargestFontTheReaderOpensWithTheLitSentenceInTheReadingBand() {
        // Alpha 1 opened with the lit sentence at the bottom edge until the next sentence lit
        // (about 10 s), when follow brought it up. Sentence 5 starts at offset 42 of block 3, which
        // at twice the font size is below the first screen; it is lit from 50 s to 55 s.
        // At a tenth of the speed sentence 5 stays lit for 48 s of the clock, however slow the device.
        val r = rig(ms = 50_200, fontScale = 2f, playing = true, speed = 0.1f)
        compose.waitUntil(3_000) { (r.vm.state.value as? ReaderUiState.Ready)?.scroll == null }
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("reader-text").fetchSemanticsNode().boundsInRoot
        val block = compose.onNodeWithTag("block-3").fetchSemanticsNode()
        val layout = layoutOf(block)!!
        val top = block.boundsInRoot.top + layout.getLineTop(layout.getLineForOffset(42)) - viewport.top
        val bottom = block.boundsInRoot.top + layout.getLineBottom(layout.getLineForOffset(layout.layoutInput.text.length - 1)) - viewport.top
        // The tiny text ends a few lines after sentence 5, so the list may reach its end before the
        // sentence reaches the top third: then it is as high as it can go.
        val range = compose.onNodeWithTag("reader-text").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        val atEnd = range.value() >= range.maxValue() - 1f
        assertTrue("sentence 5 at $top to $bottom of ${viewport.height}, list at end: $atEnd", top >= -1f && (top <= viewport.height / 3f + 1f || (atEnd && bottom <= viewport.height)))
        assertTrue("sentence 5 lit", (r.vm.lit.value.sentence) == 5)
    }

    @Test fun theTextSheetKeepsItsChoicesInTheSettings() {
        val settings = io.github.andrepaim.libretto.fake.InMemorySettings()
        rig(ms = 21_000, settings = settings)
        compose.onNodeWithContentDescription("Text size and theme").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("text-sheet"), 5_000)
        compose.onNodeWithText("Libretto’s size is added to your phone’s font size", substring = true).assertExists()
        compose.onNodeWithText("Dark").performClick()
        compose.waitForIdle()
        assertEquals(io.github.andrepaim.libretto.data.ThemeChoice.DARK, settings.theme.value)
        compose.onNodeWithTag("follow-the-voice").performClick()
        compose.waitForIdle()
        assertEquals(false, settings.followVoice.value)
        compose.onNodeWithTag("highlight-characters").performClick()
        compose.waitForIdle()
        assertEquals(false, settings.highlightCharacters.value)
        compose.onNodeWithTag("text-size").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.waitForIdle()
        assertEquals(4, settings.readerTextSize.value)
    }

    @Test fun moreOffersOnlyWhatWorksInThisBuild() {
        val opened = mutableListOf<String>()
        rig(ms = 21_000, opened = opened)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("more-sheet"), 5_000)
        compose.onNodeWithText("Contents").assertExists()
        compose.onNodeWithText("Now playing").assertExists()
        compose.onAllNodesWithText("Switch recording").assertCountEquals(0)
        compose.onNodeWithText("About this book").performClick()
        compose.waitForIdle()
        assertEquals(listOf("book"), opened)
    }

    @Test fun theLargestFontDoesNotCutTheText() {
        val r = rig(ms = 21_000, fontScale = 2f, dark = true)
        val text = (r.vm.state.value as ReaderUiState.Ready).text!!
        val problems = mutableListOf<String>()
        for (b in 0 until text.blockCount) {
            compose.onNodeWithTag("reader-text").performScrollToIndex(b)
            compose.waitForIdle()
            val node = compose.onNodeWithTag("block-$b").fetchSemanticsNode()
            val layout = layoutOf(node)
            if (layout == null) {
                problems += "block $b has no layout"
                continue
            }
            val shown = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            if (shown != text.display(b).text) problems += "block $b shows ‘$shown’"
            if ((0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 0.5f }) problems += "block $b has a line wider than the screen"
            if (layout.didOverflowHeight || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }) problems += "block $b is cut"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}

/** A reader that does nothing, for drawing the screen alone. */
object NoReaderActions : ReaderActions {
    override fun opened() {}
    override fun left() {}
    override fun viewMoved(view: ReaderViewport) {}
    override fun scrolledByHand() {}
    override fun scrollDone(serial: Long) {}
    override fun tap(sentence: Int) {}
    override fun longPress(sentence: Int) {}
    override fun dismissMenu() {}
    override fun playFrom(sentence: Int) {}
    override fun markPlace(sentence: Int) {}
    override fun moveMyPlaceHere() {}
    override fun undo() {}
    override fun backToTheVoice() {}
    override fun backToYourPlace() {}
    override fun openContents() {}
    override fun closeContents() {}
    override fun chooseChapter(index: Int) {}
    override fun togglePlay() {}
    override fun back15() {}
    override fun forward30() {}
    override fun previousSentence() {}
    override fun nextSentence() {}
    override fun playheadNow(): Playhead? = null
}
