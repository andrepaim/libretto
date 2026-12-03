package io.github.andrepaim.libretto

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.Listening
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.Reading
import io.github.andrepaim.libretto.ui.Resume
import libretto.core.ResumeButton
import libretto.core.Which
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.ui.work.RecordingRow
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkPrimary
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkUiState
import io.github.andrepaim.libretto.ui.work.actionsFor
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.home.HomeScreen
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every screen in dark theme at twice the font size (more than Android 14's 200%, which grows
 * large text less): every control fits the screen's width, keeps a 48 dp target, and no word of
 * its label is cut or ellipsised.
 */
@RunWith(AndroidJUnit4::class)
class LargeTextTest {
    @get:Rule val compose = createComposeRule()

    private val card = BookCard("11117", "The Crocodile", "Fyodor Dostoyevsky", readAlongReady = true)
    private val resume = Resume(
        Listening(1, 101_000), Reading("I", "“‘A capital idea!’ he said…”"), onePlace = true, leader = Which.AUDIO,
        main = ResumeButton.RESUME, second = null,
    )
    private val twoPlaces = resume.copy(onePlace = false, main = ResumeButton.CONTINUE_LISTENING, second = ResumeButton.CONTINUE_READING)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                LibrettoTheme(dark = true) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun checkControls(screen: String) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val minTarget = with(compose.density) { 47.5f * density }
        val problems = mutableListOf<String>()
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val b = node.boundsInRoot
            val name = describe(node)
            if (b.left < root.left - 0.5f || b.right > root.right + 0.5f) problems += "$name sticks out of the screen: $b"
            val target = node.touchBoundsInRoot
            // Nothing of it is in view: a list's row scrolled below the screen, clipped away whole.
            if (target.width <= 0f && target.height <= 0f) continue
            if (target.height < minTarget || target.width < minTarget) problems += "$name is smaller than 48 dp: $target"
        }
        val labels = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(hasClickAction())
        for (node in compose.onAllNodes(labels, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layout = layoutOf(node) ?: continue
            val name = describe(node)
            // didOverflowWidth compares with the width the paragraph was offered, not the width of
            // its lines, so it flags text that fits; measure the lines instead.
            val tooWide = (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 0.5f }
            if (tooWide || layout.didOverflowHeight) problems += "$name does not fit its box (${layout.size}, ${layout.lineCount} lines)"
            if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) }) problems += "$name is ellipsised"
            if (!node.boundsInRoot.isInside(root)) problems += "$name is outside the screen: ${node.boundsInRoot}"
        }
        assertTrue("$screen:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    private fun Rect.isInside(outer: Rect) = left >= outer.left - 0.5f && right <= outer.right + 0.5f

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

    @Test fun theCheckCatchesALabelThatIsCut() {
        show {
            androidx.compose.material3.Button(onClick = {}, modifier = androidx.compose.ui.Modifier.width(120.dp)) {
                androidx.compose.material3.Text("Continue listening", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val failure = runCatching { checkControls("A cut label") }.exceptionOrNull()
        assertTrue("the check must fail on an ellipsised label", failure is AssertionError && failure.message!!.contains("ellipsised"))
    }

    @Test fun home() {
        show {
            HomeScreen(
                HomeUiState.Ready(card, "Read by Reader A", resume, MiniPlayer(1, false, 0.1f)),
                onOpenBook = {}, onResume = {}, onRead = {}, onOpenPlayer = {}, onTogglePlay = {},
            )
        }
        checkControls("Home")
    }

    @Test fun homeWithTwoPlaces() {
        // position-rules.md P2: "Continue listening" and "Continue reading" side by side.
        show {
            HomeScreen(
                HomeUiState.Ready(card, "Read by Reader A", twoPlaces, MiniPlayer(1, false, 0.1f)),
                onOpenBook = {}, onResume = {}, onRead = {}, onOpenPlayer = {}, onTogglePlay = {},
            )
        }
        checkControls("Home with two places")
    }

    @Test fun homeWithoutABook() {
        show { HomeScreen(HomeUiState.NoBook, {}, {}, {}, {}, {}) }
        checkControls("Home without a book")
    }

    @Test fun theAuthorUnderTheShelfCoverIsWhole() {
        // Alpha 1 cut it to "Fyodor Dostoye…" at the default text size. Light and dark, default and largest text.
        var fontScale by mutableStateOf(1f)
        var dark by mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                LibrettoTheme(dark = dark) {
                    HomeScreen(
                        HomeUiState.Ready(card, "Read by Reader A", resume, MiniPlayer(1, false, 0.1f)),
                        onOpenBook = {}, onResume = {}, onRead = {}, onOpenPlayer = {}, onTogglePlay = {},
                    )
                }
            }
        }
        val problems = mutableListOf<String>()
        for ((scale, inDark) in listOf(1f to false, 1f to true, 2f to false, 2f to true)) {
            fontScale = scale
            dark = inDark
            compose.waitForIdle()
            val nodes = compose.onAllNodes(hasText(card.author!!), useUnmergedTree = true).fetchSemanticsNodes()
            if (nodes.isEmpty()) problems += "font scale $scale, dark $inDark: the author is not shown"
            for (node in nodes) {
                val layout = layoutOf(node) ?: continue
                if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.didOverflowHeight) {
                    problems += "font scale $scale, dark $inDark: the author is cut (${layout.lineCount} lines)"
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun workPageInEachDownloadState() {
        val crocodile = io.github.andrepaim.libretto.fake.FakeCatalog.WORKS.first { it.id == "w-crocodile" }.detail
        var audio by mutableStateOf<AudioOnPhone>(AudioOnPhone.Streams)
        show {
            val r = crocodile.recordings[0]
            val entry = ShelfEntry(r, crocodile.summary, audio, if (audio == AudioOnPhone.Downloaded) r.sizeBytes else 0, null)
            val rows = crocodile.recordings.map { RecordingRow(it, entry.takeIf { _ -> it.id == r.id }, it.id == r.id, it.offers.labels, null, actionsFor(entry.takeIf { _ -> it.id == r.id })) }
            WorkScreen(WorkUiState.Ready(crocodile, rows, emptyList(), WorkPrimary.PLAY), WorkActions())
        }
        for (each in listOf(AudioOnPhone.Streams, AudioOnPhone.AskMobileData(61_000_000, 0, 4), AudioOnPhone.Downloading(1, 4, 20_000_000, 61_000_000), AudioOnPhone.Downloaded)) {
            audio = each
            compose.waitForIdle()
            checkControls("Work page, $each")
        }
    }

    @Test fun player() {
        show {
            PlayerScreen(
                PlayerUiState.Ready(
                    book = card, readBy = "Read by Reader A", readAlong = ReadAlong.READY, partTitle = "Chapter One",
                    partNumber = 1, partCount = 4, positionMs = 101_000, partDurationMs = 1_947_000, bookPositionMs = 101_000,
                    bookDurationMs = 5_460_000, isPlaying = true, speed = 1f, download = DownloadState.Downloaded,
                ),
                onBack = {}, onTogglePlay = {}, onBack15 = {}, onForward30 = {}, onSeek = {}, onReadAlong = {},
            )
        }
        checkControls("Player")
    }

    @Test fun reader() {
        // The tiny pack's text, linked, paused with a sentence lit; the pill, the chip and Move my place here all showing.
        val installed = (io.github.andrepaim.libretto.data.BundledPack.load(TestContainers.tinyPack) as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        val text = io.github.andrepaim.libretto.reader.ReaderText(installed.edition!!, installed.rules(TestContainers.tinyOnPhone).map)
        val lit = mutableStateOf(io.github.andrepaim.libretto.reader.LitView(sentence = 4, linked = true))
        show {
            ReaderScreen(
                ReaderUiState.Ready(
                    "The Lantern", text, io.github.andrepaim.libretto.ui.reader.ReadAlongMode.LINKED, DownloadState.Downloaded,
                    partNumber = 1, partCount = 2, positionMs = 44_000, partDurationMs = 150_000, isPlaying = false,
                    pill = libretto.core.Pill.BACK_TO_YOUR_PLACE, offerMoveHere = true,
                    chip = io.github.andrepaim.libretto.ui.reader.ChipView(io.github.andrepaim.libretto.ui.reader.ReaderChip.Moved(1, 101_000, "I"), undo = true),
                ),
                lit, NoReaderActions, onBack = {},
            )
        }
        checkControls("Reader")
    }

    @Test fun readerWaitingForTheAudio() {
        // P21: the banner over the text and the dock of three buttons.
        val installed = (io.github.andrepaim.libretto.data.BundledPack.load(TestContainers.tinyPack) as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        val text = io.github.andrepaim.libretto.reader.ReaderText(installed.edition!!, installed.rules(emptyList()).map)
        val lit = mutableStateOf(io.github.andrepaim.libretto.reader.LitView(waiting = true))
        show {
            ReaderScreen(
                ReaderUiState.Ready(
                    "The Lantern", text, io.github.andrepaim.libretto.ui.reader.ReadAlongMode.WAITING, DownloadState.Downloading(0, 2, 300_000, 2_000_000),
                    partNumber = 1, partCount = 2, positionMs = 40_000, partDurationMs = 150_000, isPlaying = true,
                ),
                lit, NoReaderActions, onBack = {},
            )
        }
        checkControls("Reader, waiting for the audio")
    }
}
