package io.github.andrepaim.libretto

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.ui.Listening
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.home.HomeScreen
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.transcript.StatusLine
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.transcript.TranscriptUi
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.ResumeButton
import libretto.core.Which
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Home's Continue card of an audio-only recording with a transcript. Found on the emulator with a
 * real LibriVox recording: the card said "Audio only: nothing to read along with yet." of a
 * recording whose transcript the player, the book page and My books showed.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HomeTranscriptCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theCardSaysTheRecordingHasATranscriptOnceSomeOfItIsMade() {
        val status = MutableStateFlow<TranscriptStatus?>(TranscriptStatus.NOT_MADE)
        val transcripts = TranscriptUi(status = { id -> if (id == "16158") status else MutableStateFlow(null) }, act = { _, _, _ -> })
        val resume = Resume(Listening(2, 776_000), null, onePlace = true, leader = Which.AUDIO, main = ResumeButton.RESUME, second = null)
        val state = mutableStateOf<HomeUiState>(
            HomeUiState.Ready(BookCard("16158", "The Crocodile", "Fyodor Dostoyevsky", readAlongReady = false), "Read by Phillip Cryan", resume, MiniPlayer(2, false, 0.5f), offers = Offers.AUDIO_ONLY),
        )
        compose.setContent { LibrettoTheme(dark = false) { HomeScreen(state.value, {}, {}, {}, {}, {}, transcripts = transcripts) } }
        // None made yet: audio only.
        // The line is inside the card's clickable row, whose semantics merge it: looked for unmerged.
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("continue-why", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag("continue-why") and hasText("nothing to read along with yet", substring = true), useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("label-AUDIO_ONLY", useUnmergedTree = true).onFirst().assertExists()
        // Some of it is on the phone: the label and the line say so.
        status.value = TranscriptStatus(StatusLine.Making(0, 1, 40), listOf(TranscriptAction.CANCEL), hasText = true, progress = 0.4f, requested = true)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("continue-why") and hasText("A transcript made from the audio follows the voice", substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithTag("label-TRANSCRIPT", useUnmergedTree = true).onFirst().assertExists()
        compose.onAllNodesWithTag("label-AUDIO_ONLY", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasText("nothing to read along with yet", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }
}
