package io.github.andrepaim.libretto

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeCompanion
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.transcript.TranscriptCompanion
import io.github.andrepaim.libretto.ui.transcript.TranscriptScreen
import io.github.andrepaim.libretto.ui.transcript.TranscriptViewModel
import io.github.andrepaim.libretto.ui.work.RecordingActions
import io.github.andrepaim.libretto.ui.work.RecordingRow
import io.github.andrepaim.libretto.ui.work.actionsFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.AudioPlace
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Faults found by the outside review of the screens (round 1) that show only in Compose: each
 * test fails on the code as it is and is ignored until its issue is fixed.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ScreensReviewRound1Test {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { LibrettoTheme { content() } }
        compose.waitForIdle()
    }

    /**
     * A recording the catalog no longer lists, with its audio on the phone, offers Delete audio
     * (WorkViewModel.kt, actionsFor). Its confirmation says the audio can be downloaded again,
     * which it cannot: the recording can neither stream nor download.
     */
    @Ignore("issue pending: Delete audio promises a download again for audio that cannot be downloaded")
    @Test fun deletingTheAudioOfAnUnlistedRecordingDoesNotPromiseItBack() {
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        val entry = ShelfEntry(alice.recordings[0], alice.summary, AudioOnPhone.Downloaded, 41_000_000, null, listed = false, canStream = false)
        val row = RecordingRow(alice.recordings[0], entry, selected = true, labels = emptyList(), note = null, actions = actionsFor(entry))
        show { RecordingActions(row) {} }
        compose.onNodeWithText("Delete audio").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Delete the audio?"), 5_000)
        compose.onAllNodesWithText("download the audio again", substring = true).assertCountEquals(0)
    }

    /**
     * For a recording followed from its transcript, the companion sends the transcript made on the
     * phone. The consent names only "The book’s text up to your place".
     */
    @Ignore("issue pending: The companion's consent does not say a transcript is sent")
    @Test fun theConsentForATranscriptRecordingNamesTheTranscript() {
        val limits = MutableStateFlow<Limit?>(Limit.Heard(part = 0, ms = 250_000, title = "Night 1", opening = "It was a wonderful night"))
        val fake = FakeCompanion(scope, limits, noPlace = NoPlace.NO_TEXT, signedIn = false, bookTitle = "White Nights")
        val vm = CompanionViewModel({ fake }, languages = { listOf("en") })
        show { CompanionHost(vm, onOpenReader = {}) { Box { CompanionSpark({ vm.open(Origin.PLAYER) }) } } }
        compose.onNodeWithTag("companion-spark").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Use the companion with your ChatGPT account"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("transcript", substring = true, ignoreCase = true), 5_000)
    }

    /** Every custom accessibility action of [tag]'s node, run one after the other; true when [reached] holds after one. */
    private fun anActionReaches(tag: String, reached: () -> Boolean): Boolean {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val actions = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        for (a in actions) {
            compose.runOnIdle { a.action() }
            compose.waitForIdle()
            if (reached()) return true
        }
        return false
    }

    /**
     * The transcript page's paragraph exposes a click and a long-click to TalkBack, both for its
     * first phrase (TranscriptScreen.kt, `Paragraph`). A phrase after the first cannot be reached
     * through the accessibility tree.
     */
    @Ignore("issue pending: TalkBack cannot reach a sentence or phrase after the first in a block")
    @Test fun talkBackReachesTheSecondPhraseOfAParagraph() {
        val white = FakeCatalog.WORKS.first { it.id == "w-white-nights" }.recordings[0]
        val book = BookInfo(
            librivoxId = white.id, title = "White Nights", author = "Fyodor Dostoevsky", readers = listOf("Reader Q"),
            files = List(white.partCount) { AudioFile("$it.mp3", "Night ${it + 1}", 0, "a".repeat(40), 60_000) },
            readAlong = ReadAlong.AUDIO_ONLY, chapters = emptyList(),
        )
        val phrases = listOf(
            Phrase(0, 3_000, "It was a wonderful night, such a night as is only possible when we are young."),
            Phrase(3_200, 6_000, "The sky was so starry, so bright."),
        )
        val part = PartTranscript(white.id, 0, "0.mp3", AudioIdentity(null, null), 60_000, libretto.core.transcript.SpeechModel("tiny", null), "en", null, 60_000, true, phrases)
        val transcripts = FakeTranscripts().apply { set(white.id, RecordingTranscript.of(white.id, white.partCount, listOf(part)) { null }) }
        val books = object : BookRepository {
            override val book = MutableStateFlow<BookState>(BookState.Ready(book))
            override val download = MutableStateFlow<DownloadState>(DownloadState.Downloaded)
            override val rulesBook = MutableStateFlow<RulesBook?>(null)
            override fun startDownload() {}
        }
        val player = FakePlayer().also { it.load(book.files, null); it.seekTo(0, 30_000) }
        val page = TranscriptViewModel(transcripts, books, player, MutableStateFlow(true), InMemoryPositionStore())
        show {
            TranscriptScreen(page.state.collectAsStateWithLifecycle().value, page.lit.collectAsStateWithLifecycle(), page, {}, InMemorySettings(), {}, {}, TranscriptCompanion({}, { _, _, _ -> }, { _, _, _ -> }))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("para-0-0"), 10_000)
        assertTrue(
            "an accessibility action moves the audio to the second phrase",
            anActionReaches("para-0-0") { player.state.value.positionMs == 3_200L },
        )
    }

    /**
     * The reader's sentences are tapped and long-pressed through pointer gestures alone
     * (BookBlock.kt, `detectTapGestures`); a block's text carries no accessibility action, so the
     * second sentence of a block cannot be chosen through the accessibility tree. In the tiny
     * pack, block 3 holds sentences 4 (44 s) and 5 (50 s).
     */
    @Ignore("issue pending: TalkBack cannot reach a sentence or phrase after the first in a block")
    @Test fun talkBackReachesTheSecondSentenceOfABlock() {
        val books = BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(TestContainers.tinyPack, Dispatchers.IO), SimulatedDownloads(scope, onPhone = TestContainers.tinyOnPhone), scope)
        val player = ReaderTest.RecordingPlayer()
        val vm = ReaderViewModel(books, player, InMemoryPositionStore())
        compose.waitUntil(10_000) { (vm.state.value as? ReaderUiState.Ready)?.text != null }
        val installed = (books.book.value as BookState.Ready).installed!!
        player.load(installed.files, AudioPlace(installed.recording, 0, installed.files[0].sha1, 21_000))
        show { ReaderScreen(vm.state.collectAsState().value, vm.lit.collectAsState(), vm, onBack = {}, settings = InMemorySettings()) }
        compose.waitUntilAtLeastOneExists(hasTestTag("block-3"), 10_000)
        assertTrue(
            "an accessibility action plays from sentence 5",
            anActionReaches("block-3") { "seek 0 50000" in player.commands },
        )
    }
}
