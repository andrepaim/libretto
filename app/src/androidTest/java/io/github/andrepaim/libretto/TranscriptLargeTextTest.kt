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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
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
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.FakeSpeechSetup
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import io.github.andrepaim.libretto.ui.components.COVER_TAG
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.mybooks.MyBooksScreen
import io.github.andrepaim.libretto.ui.mybooks.MyBooksTab
import io.github.andrepaim.libretto.ui.mybooks.MyBooksViewModel
import io.github.andrepaim.libretto.ui.mybooks.SpeechStorage
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerTranscript
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.transcript.MakeTranscriptHost
import io.github.andrepaim.libretto.ui.transcript.MakeTranscriptViewModel
import io.github.andrepaim.libretto.ui.transcript.TranscriptCompanion
import io.github.andrepaim.libretto.ui.transcript.TranscriptScreen
import io.github.andrepaim.libretto.ui.transcript.TranscriptUi
import io.github.andrepaim.libretto.ui.transcript.TranscriptViewModel
import io.github.andrepaim.libretto.ui.transcript.statusOf
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkUiState
import io.github.andrepaim.libretto.ui.work.WorkViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The transcripts' screens in dark theme at twice the font size, as LibraryLargeTextTest checks
 * the others: the book page's transcript line in each state, the Make transcript sheet, the
 * player's way in, the transcript page, and the speech model on My books' storage line.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TranscriptLargeTextTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val catalog = FakeCatalog(scope, searchDelayMs = 50, refreshMs = 200)
    private val library = FakeLibrary(scope, seeded = true, stepMs = 60_000)
    private val transcripts = FakeTranscripts()
    private val speech = FakeSpeechSetup(chosen = SpeechModel.TINY, onPhone = setOf("tiny"))
    private val white = FakeCatalog.WORKS.first { it.id == "w-white-nights" }.recordings[0]

    private val shown = mutableStateOf<(@Composable () -> Unit)?>(null)

    private fun show(content: @Composable () -> Unit) {
        val first = shown.value == null
        shown.value = content
        if (first) {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    LibrettoTheme(dark = true) { shown.value?.invoke() }
                }
            }
        }
        compose.waitForIdle()
    }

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

    /** CompanionLargeTextTest's check, over every window (a sheet is a window of its own), against the screen's width. */
    private fun check(screen: String) {
        compose.waitForIdle()
        val width = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.widthPixels.toFloat()
        val root = Rect(0f, 0f, width, Float.MAX_VALUE)
        val minTarget = with(compose.density) { 47.5f * density }
        val problems = mutableListOf<String>()
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val b = node.boundsInRoot
            val name = describe(node)
            if (b.width <= 0f || b.height <= 0f) continue // scrolled out of a sheet
            if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Drag handle") } == true) continue
            if (b.left < root.left - 0.5f || b.right > root.right + 0.5f) problems += "$name sticks out of the screen: $b"
            val target = node.touchBoundsInRoot
            if (target.height < minTarget || target.width < minTarget) problems += "$name is smaller than 48 dp: $target"
            val words = node.config.getOrNull(SemanticsProperties.Text) ?: node.config.getOrNull(SemanticsProperties.ContentDescription)
            if (words.isNullOrEmpty() && node.config.getOrNull(SemanticsProperties.EditableText) == null) problems += "$name has no words for a screen reader"
        }
        val labels = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        for (node in compose.onAllNodes(labels, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layout = layoutOf(node) ?: continue
            // A cover's type is fixed, whatever the font size, and clips a long title on purpose.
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

    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(30_000) { what() }

    private fun progress(whole: WholeState, parts: List<PartState>, requested: Boolean = true) = TranscriptProgress(white.id, parts, requested, 0, whole, known = true)

    private fun all(s: PartState) = List(white.partCount) { s }

    @Test fun theBookPageInEachStateAndTheSheet() {
        val vm = WorkViewModel(catalog, library)
        val make = MakeTranscriptViewModel(transcripts, speech, download = {})
        val ui = TranscriptUi.of(make)
        show {
            WorkScreen(vm.state.collectAsStateWithLifecycle().value, WorkActions(onSelect = vm::select), transcripts = ui)
            MakeTranscriptHost(make)
        }
        compose.runOnIdle { vm.show("w-white-nights") }
        waitUntil { vm.state.value is WorkUiState.Ready }
        check("Not made")
        val states = listOf(
            "Waiting for the model, downloading" to progress(WholeState.Queued(Wait.MODEL), all(PartState.Queued(Wait.MODEL, 0))),
            "Being made" to progress(WholeState.Running(0, 40), listOf(PartState.Running(40)) + List(white.partCount - 1) { PartState.Queued(Wait.TURN, 0) }),
            // The first part ready and the second being made, with its long title and the estimate: every line under the status.
            "A part ready, the next being made" to progress(WholeState.Running(1, 40), listOf(PartState.Done, PartState.Running(40)) + List(white.partCount - 2) { PartState.Queued(Wait.TURN, 0) }).copy(
                titles = List(white.partCount) { "The second night, in which the dreamer tells Nastenka the story of his life" },
                listening = 0, estimateMs = 6 * 60_000L,
            ),
            "Stopped" to progress(WholeState.Partly(30), listOf(PartState.Partly(30)) + List(white.partCount - 1) { PartState.None() }, requested = false),
            "Made" to progress(WholeState.Done, all(PartState.Done), requested = false),
            "Failed" to progress(WholeState.Failed(listOf(0)), listOf(PartState.Failed(libretto.core.transcript.PartFailure(libretto.core.transcript.FailReason.DAMAGED_AUDIO, "x"), 10)) + List(white.partCount - 1) { PartState.Done }),
        )
        speech.downloadState.value = ModelDownload.Running(SpeechModel.TINY, 30_000_000)
        for ((name, p) in states) {
            compose.runOnIdle { transcripts.set(p) }
            compose.waitForIdle()
            check(name)
        }
        compose.runOnIdle { speech.downloadState.value = ModelDownload.Waiting(SpeechModel.TINY, true); transcripts.set(states[0].second) }
        check("The model waits for Wi-Fi")
        val first = MakeTranscriptViewModel(transcripts, FakeSpeechSetup(), download = {})
        show { MakeTranscriptHost(first) }
        compose.runOnIdle { first.make(white.id, audioReady = true) }
        compose.waitUntilAtLeastOneExists(hasTestTag("make-sheet"), 30_000)
        check("The Make transcript sheet")
        compose.runOnIdle { first.dismiss(); first.make(white.id, audioReady = false) }
        compose.waitUntilAtLeastOneExists(hasTestTag("needs-audio"), 30_000)
        check("Download the audio first")
    }

    private val book = BookInfo(
        librivoxId = white.id, title = "White Nights", author = "Fyodor Dostoevsky", readers = listOf("Reader Q"),
        files = List(white.partCount) { AudioFile("$it.mp3", "Night ${it + 1}", 0, "a".repeat(40), 60_000) },
        readAlong = ReadAlong.AUDIO_ONLY, chapters = emptyList(),
    )

    private fun text(): RecordingTranscript {
        val phrases = listOf(
            Phrase(0, 3_000, "It was a wonderful night, such a night as is only possible when we are young, dear reader."),
            Phrase(3_200, 6_000, "The sky was so starry, so bright."),
            Phrase(9_000, 12_000, "Nastenka looked at me and laughed."),
        )
        val p0 = PartTranscript(white.id, 0, "0.mp3", AudioIdentity(null, null), 60_000, libretto.core.transcript.SpeechModel("tiny", null), "en", null, 60_000, true, phrases)
        return RecordingTranscript.of(white.id, white.partCount, listOf(p0)) { null }
    }

    @Test fun thePlayerAndTheTranscriptPage() {
        transcripts.set(white.id, text())
        transcripts.set(progress(WholeState.Running(1, 20), listOf(PartState.Done, PartState.Running(40)) + List(white.partCount - 2) { PartState.Queued(Wait.TURN, 0) }))
        val make = MakeTranscriptViewModel(transcripts, speech, download = {})
        val ui = TranscriptUi.of(make)
        val player = PlayerUiState.Ready(
            book = BookCard(white.id, "White Nights", "Fyodor Dostoevsky", readAlongReady = false), readBy = "Read by Reader Q",
            readAlong = ReadAlong.AUDIO_ONLY, partTitle = "Night 1", partNumber = 1, partCount = white.partCount, positionMs = 4_000,
            partDurationMs = 60_000, bookPositionMs = 4_000, bookDurationMs = white.durationMs, isPlaying = false, speed = 1f,
            download = DownloadState.Downloaded, offers = io.github.andrepaim.libretto.library.Offers.AUDIO_ONLY,
        )
        show {
            PlayerScreen(player, {}, {}, {}, {}, {}, onReadAlong = null, transcript = PlayerTranscript(ui.statusOf(white.id), {}, {}, onCompanion = {}))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("player-transcript"), 30_000)
        check("The player, a transcript being made")
        val books = object : BookRepository {
            override val book = MutableStateFlow<BookState>(BookState.Ready(this@TranscriptLargeTextTest.book))
            override val download = MutableStateFlow<DownloadState>(DownloadState.Downloaded)
            override val rulesBook = MutableStateFlow<RulesBook?>(null)
            override fun startDownload() {}
        }
        val fake = FakePlayer().also { it.load(book.files, null); it.seekTo(0, 4_000) }
        val page = TranscriptViewModel(transcripts, books, fake, MutableStateFlow(true), io.github.andrepaim.libretto.fake.InMemoryPositionStore())
        show {
            TranscriptScreen(page.state.collectAsStateWithLifecycle().value, page.lit.collectAsStateWithLifecycle(), page, {}, InMemorySettings(), {}, {}, TranscriptCompanion({}, { _, _, _ -> }, { _, _, _ -> }))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("para-0-0"), 30_000)
        check("The transcript page")
        compose.runOnIdle { page.longPress(libretto.core.transcript.PhraseRef(0, 1)) }
        compose.waitUntilAtLeastOneExists(hasTestTag("phrase-menu"), 30_000)
        check("The long-press menu")
    }

    @Test fun theSpeechModelOnTheStorageLine() {
        val vm = MyBooksViewModel(library)
        speech.bytes.value = 48_000
        show {
            MyBooksScreen(
                vm.state.collectAsStateWithLifecycle().value, vm::select, vm::setFilter, {}, vm::act,
                speech = SpeechStorage(speech.models.collectAsStateWithLifecycle().value, speech.transcriptBytes.collectAsStateWithLifecycle().value, speech::delete, speech::refresh),
            )
        }
        compose.runOnIdle { vm.select(MyBooksTab.DOWNLOADED) }
        compose.waitUntilAtLeastOneExists(hasTestTag("storage-model-tiny"), 30_000)
        check("My books, the storage line with the speech model")
    }
}
