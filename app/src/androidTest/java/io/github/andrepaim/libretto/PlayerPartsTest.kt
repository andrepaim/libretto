package io.github.andrepaim.libretto

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.ui.components.COVER_TAG
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.player.PlayerPart
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerTranscript
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.transcript.StatusDetail
import io.github.andrepaim.libretto.ui.transcript.StatusLine
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player's list of parts (its Contents button) and the status of a transcript being made, on
 * a device: a book of 100 parts whose titles wrap at twice the font size, opened at the part
 * playing; a tap that changes part and keeps playing; and the words that say what can be read now.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PlayerPartsTest {
    @get:Rule val compose = createComposeRule()

    private val shown = mutableStateOf<(@Composable () -> Unit)?>(null)
    private var fontScale = 1f

    private fun show(scale: Float = 1f, content: @Composable () -> Unit) {
        val first = shown.value == null
        fontScale = scale
        shown.value = content
        if (first) {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                    LibrettoTheme(dark = fontScale > 1f) { shown.value?.invoke() }
                }
            }
        }
        compose.waitForIdle()
    }

    private val titles = List(100) { i ->
        if (i % 3 == 0) "Book ${i / 10 + 1}, chapter ${i + 1}: In which the travellers lose their way in the long wood and find it again by the river" else "Chapter ${i + 1}"
    }

    private fun ready(current: Int, playing: Boolean = true) = PlayerUiState.Ready(
        book = BookCard("90100", "A Long Book", "An Author", readAlongReady = false), readBy = "Read by Reader Q",
        readAlong = ReadAlong.AUDIO_ONLY, partTitle = titles[current], partNumber = current + 1, partCount = 100,
        positionMs = 192_000, partDurationMs = 1_080_000, bookPositionMs = current * 1_080_000L, bookDurationMs = 100 * 1_080_000L,
        isPlaying = playing, speed = 1f, download = DownloadState.Downloaded, offers = Offers.AUDIO_ONLY,
        parts = List(100) { i ->
            val play = when (i % 4) {
                0 -> PartPlay.ON_PHONE
                1 -> PartPlay.STREAMED
                2 -> PartPlay.WAITS_FOR_DOWNLOAD
                else -> PartPlay.WAITS_FOR_WIFI
            }
            PlayerPart(titles[i], 1_080_000, play, readAlong = false)
        },
    )

    private fun transcriptParts() = List(100) { i ->
        when {
            i < 56 -> PartState.Done
            i == 56 -> PartState.Running(40)
            i == 60 -> PartState.Failed(libretto.core.transcript.PartFailure(libretto.core.transcript.FailReason.RECOGNISER, "x"), 0)
            else -> PartState.Queued(Wait.TURN, 0)
        }
    }

    private fun making(readNow: Int?) = TranscriptStatus(
        StatusLine.Making(56, 100, 40), listOf(TranscriptAction.CANCEL), hasText = true, progress = 0.4f, requested = true,
        detail = StatusDetail(partCount = 100, ready = 56, failed = 1, readNow = readNow, title = titles[56], estimate = io.github.andrepaim.libretto.transcripts.Estimate.Minutes(6)),
        parts = transcriptParts(),
    )

    private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action(results)
        return results.firstOrNull()
    }

    private fun describe(node: SemanticsNode): String {
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
        val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        return "‘" + (text ?: description ?: "node ${node.id}") + "’"
    }

    /** TranscriptLargeTextTest's check: every target 48 dp and on the screen, every text whole in its box. */
    private fun check(screen: String) {
        compose.waitForIdle()
        val width = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.widthPixels.toFloat()
        val root = Rect(0f, 0f, width, Float.MAX_VALUE)
        val minTarget = with(compose.density) { 47.5f * density }
        val problems = mutableListOf<String>()
        // A row cut by the list's edge (scrolled partly out of it) is measured only where it shows: it is left out.
        val list = compose.onAllNodes(hasTestTag("parts-list")).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val b = node.boundsInRoot
            val name = describe(node)
            if (b.width <= 0f || b.height <= 0f) continue
            if (list != null && b.left >= list.left - 0.5f && b.right <= list.right + 0.5f && (b.top <= list.top + 0.5f || b.bottom >= list.bottom - 0.5f)) continue
            if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Drag handle") } == true) continue
            if (b.left < root.left - 0.5f || b.right > root.right + 0.5f) problems += "$name sticks out of the screen: $b"
            val target = node.touchBoundsInRoot
            if (target.height < minTarget || target.width < minTarget) problems += "$name is smaller than 48 dp: $target"
        }
        val labels = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        for (node in compose.onAllNodes(labels, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layout = layoutOf(node) ?: continue
            if (generateSequence(node.parent) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == COVER_TAG }) continue
            val name = describe(node)
            val tooWide = (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 0.5f }
            if (tooWide || layout.didOverflowHeight) problems += "$name does not fit its box (${layout.size}, ${layout.lineCount} lines)"
            if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) }) problems += "$name is ellipsised"
            val b = node.boundsInRoot
            if (b.width > 0f && (b.left < -0.5f || b.right > width + 0.5f)) problems += "$name is outside the screen: $b"
        }
        assertTrue("$screen:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun aBookOfAHundredPartsAtTwiceTheFontSizeOpensAtThePartPlaying() {
        show(scale = 2f) {
            PlayerScreen(ready(57), {}, {}, {}, {}, {}, onReadAlong = null, transcript = PlayerTranscript(making(readNow = 57), {}, {}))
        }
        check("The player with a transcript being made")
        compose.onNodeWithTag("player-contents").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("parts-sheet"), 30_000)
        // Opened at the part playing, which is marked.
        compose.onNodeWithTag("part-57").assertIsDisplayed().assertIsSelected()
        compose.onNode(hasText("Now playing · 3:12 of 18:00", substring = true)).assertExists()
        check("The list of parts, at the part playing")
        // Further down: parts waiting, one failed, and the last.
        compose.onNodeWithTag("parts-list").performScrollToKey(60)
        compose.onNode(hasText("Transcript failed", substring = true)).assertExists()
        check("The list of parts, a failed part")
        compose.onNodeWithTag("parts-list").performScrollToKey(99)
        compose.onNodeWithTag("part-99").assertIsDisplayed()
        check("The list of parts, its end")
        compose.onNodeWithTag("parts-list").performScrollToKey(0)
        compose.onNodeWithTag("part-0").assert(hasText("Transcript ready", substring = true))
        check("The list of parts, its start")
    }

    @Test fun theStatusSaysWhatCanBeReadNowAndTheWayIn() {
        show {
            PlayerScreen(ready(56), {}, {}, {}, {}, {}, onReadAlong = null, transcript = PlayerTranscript(making(readNow = 56), {}, {}))
        }
        compose.onNode(hasText("Making the transcript · Part 57 of 100 · 40%")).assertExists()
        compose.onNode(hasText("about 6 minutes for this part", substring = true)).assertExists()
        compose.onNode(hasText("Part 57 can be read now · 56 of 100 parts ready · 1 failed")).assertExists()
        compose.onNodeWithTag("player-transcript").assertExists()
    }

    private val book = BookInfo(
        librivoxId = "90100", title = "A Long Book", author = "An Author", readers = listOf("Reader Q"),
        files = List(100) { AudioFile("$it.mp3", titles[it], 0, "a".repeat(40), 1_080_000) },
        readAlong = ReadAlong.AUDIO_ONLY, chapters = emptyList(),
    )

    @Test fun aTapGoesToThePartAndKeepsPlaying() {
        val books = object : BookRepository {
            override val book = MutableStateFlow<BookState>(BookState.Ready(this@PlayerPartsTest.book))
            override val download = MutableStateFlow<DownloadState>(DownloadState.Downloaded)
            override val rulesBook = MutableStateFlow<RulesBook?>(null)
            override fun startDownload() {}
        }
        val player = FakePlayer().also { it.load(book.files, null); it.seekTo(5, 60_000) }
        val vm = PlayerViewModel(books, player, InMemoryPositionStore())
        show {
            PlayerScreen(vm.state.collectAsStateWithLifecycle().value, {}, vm::togglePlay, vm::back15, vm::forward30, vm::seekToFraction, onReadAlong = null, actions = vm.actions)
        }
        compose.runOnIdle { vm.togglePlay() }
        compose.waitUntil(30_000) { player.state.value.isPlaying }
        compose.onNodeWithTag("player-contents").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("parts-sheet"), 30_000)
        compose.onNodeWithTag("part-5").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("part-7").performClick()
        compose.waitUntil(30_000) { player.state.value.fileIndex == 7 }
        assertEquals(0L, player.state.value.positionMs)
        assertTrue("it goes on playing", player.state.value.isPlaying)
        compose.waitUntilDoesNotExist(hasTestTag("parts-sheet"), 30_000)
        // Paused, a tap keeps it paused.
        compose.runOnIdle { vm.togglePlay() }
        compose.onNodeWithTag("player-contents").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("parts-sheet"), 30_000)
        compose.onNodeWithTag("parts-list").performScrollToKey(2)
        compose.onNodeWithTag("part-2").performClick()
        compose.waitUntil(30_000) { player.state.value.fileIndex == 2 }
        assertTrue("it stays paused", !player.state.value.isPlaying)
    }
}
