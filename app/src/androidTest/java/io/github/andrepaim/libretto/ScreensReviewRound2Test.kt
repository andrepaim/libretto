package io.github.andrepaim.libretto

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerTranscript
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.transcript.StatusLine
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction
import io.github.andrepaim.libretto.ui.transcript.TranscriptCompanion
import io.github.andrepaim.libretto.ui.transcript.TranscriptScreen
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.transcript.TranscriptViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Faults found by the outside review of the screens (round 2) that show only in Compose (#155,
 * #168), each test written to fail on the code before its fix. Emulators only.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ScreensReviewRound2Test {
    @get:Rule val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { LibrettoTheme { content() } }
        compose.waitForIdle()
    }

    /** An audio-only recording [id] whose transcript is made: the overflow menu offers Remove transcript. */
    private fun audioOnly(id: String, title: String) = PlayerUiState.Ready(
        book = BookCard(id, title, "An Author", readAlongReady = false), readBy = "Read by Reader Q",
        readAlong = ReadAlong.AUDIO_ONLY, partTitle = "Part 1", partNumber = 1, partCount = 3,
        positionMs = 60_000, partDurationMs = 600_000, bookPositionMs = 60_000, bookDurationMs = 1_800_000,
        isPlaying = false, speed = 1f, download = DownloadState.Downloaded, offers = Offers.AUDIO_ONLY,
    )

    private val made = TranscriptStatus(StatusLine.Made, listOf(TranscriptAction.REMOVE), hasText = true)

    /**
     * #155: the confirmation of Remove transcript names the recording it was asked for and is for
     * that one only: a switch that ends while it is open takes it away, and nothing is removed.
     * Before, it removed the transcript of whatever recording the player showed when confirmed.
     */
    @Test fun aRemovalConfirmedAfterASwitchNeverRemovesTheOtherRecordingsTranscript() {
        val shown = mutableStateOf(audioOnly("90101", "The First Book"))
        val removed = mutableListOf<String>()
        show {
            val s = shown.value
            // As LibrettoApp builds it: the action goes to the recording of the state shown now.
            PlayerScreen(
                state = s, onBack = {}, onTogglePlay = {}, onBack15 = {}, onForward30 = {}, onSeek = {}, onReadAlong = null,
                transcript = PlayerTranscript(made, onOpen = {}, onAction = { a -> if (a == TranscriptAction.REMOVE) removed += s.book.librivoxId }),
            )
        }
        compose.onNodeWithTag("player-more").performClick()
        compose.onNodeWithTag("menu-remove-transcript").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Remove the transcript of “The First Book”?"), 5_000)
        // The switch to another recording, chosen a moment before, ends now.
        shown.value = audioOnly("90102", "The Second Book")
        compose.waitUntilDoesNotExist(hasText("Remove the transcript", substring = true), 5_000)
        assertEquals("nothing removed", emptyList<String>(), removed)
        // Asked again for the recording shown, it removes that one.
        compose.onNodeWithTag("player-more").performClick()
        compose.onNodeWithTag("menu-remove-transcript").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Remove the transcript of “The Second Book”?"), 5_000)
        // The dialog's button: the player's own status line also offers Remove transcript.
        compose.onNode(hasText("Remove transcript") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { removed.isNotEmpty() }
        assertEquals(listOf("90102"), removed)
    }

    /**
     * #168: TalkBack's "Options for …" on a phrase opens its menu with the phrase's name (its first
     * name after its first word), as a long-press on that name would, so "Who is this?" is there.
     * The reader's sentences do the same (BookBlock.kt).
     */
    @Test fun talkBackReachesWhoIsThisForANameInAPhrase() {
        val book = BookInfo(
            librivoxId = "90103", title = "Alice", author = "Lewis Carroll", readers = listOf("Reader Q"),
            files = listOf(AudioFile("0.mp3", "Chapter 1", 0, "a".repeat(40), 60_000)),
            readAlong = ReadAlong.AUDIO_ONLY, chapters = emptyList(),
        )
        val phrases = listOf(
            Phrase(0, 3_000, "Alice was beginning to get very tired."),
            Phrase(3_200, 6_000, "Then the White Rabbit ran close by her."),
        )
        val part = PartTranscript(book.librivoxId, 0, "0.mp3", AudioIdentity(null, null), 60_000, libretto.core.transcript.SpeechModel("tiny", null), "en", null, 60_000, true, phrases)
        val transcripts = FakeTranscripts().apply { set(book.librivoxId, RecordingTranscript.of(book.librivoxId, 1, listOf(part)) { null }) }
        val books = object : BookRepository {
            override val book = MutableStateFlow<BookState>(BookState.Ready(book))
            override val download = MutableStateFlow<DownloadState>(DownloadState.Downloaded)
            override val rulesBook = MutableStateFlow<RulesBook?>(null)
            override fun startDownload() {}
        }
        val player = FakePlayer().also { it.load(book.files, null) }
        val page = TranscriptViewModel(transcripts, books, player, MutableStateFlow(true), InMemoryPositionStore())
        show {
            TranscriptScreen(page.state.collectAsStateWithLifecycle().value, page.lit.collectAsStateWithLifecycle(), page, {}, InMemorySettings(), {}, {}, TranscriptCompanion({}, { _, _, _ -> }, { _, _, _ -> }))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("para-0-0"), 10_000)
        val node = compose.onNodeWithTag("para-0-0", useUnmergedTree = true).fetchSemanticsNode()
        val options = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().first { it.label.startsWith("Options for") && it.label.contains("Then the White") }
        compose.runOnIdle { options.action() }
        compose.waitUntilAtLeastOneExists(hasTestTag("phrase-menu"), 5_000)
        compose.waitUntilAtLeastOneExists(hasTestTag("menu-who"), 5_000)
        compose.waitUntilAtLeastOneExists(hasText("White Rabbit"), 5_000)
    }
}
