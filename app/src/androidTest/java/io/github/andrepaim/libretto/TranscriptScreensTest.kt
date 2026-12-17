package io.github.andrepaim.libretto

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeSpeechSetup
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import io.github.andrepaim.libretto.ui.transcript.LitPhrase
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Transcripts in the whole app over the stand-ins (fake/FakeTranscripts, FakeSpeechSetup): Make
 * transcript on the book page with the download first and the sheet the first time, every status
 * a recording shows with its actions, the player's way in, and the transcript page with its parts,
 * gaps, the phrase spoken, a tap, following and Back to the voice, and the long-press menu.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TranscriptScreensTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val wait = 20_000L
    private val white = FakeCatalog.WORKS.first { it.id == "w-white-nights" }.recordings[0]

    private lateinit var container: DefaultAppContainer
    private val transcripts get() = container.transcripts as FakeTranscripts
    private val speech get() = container.speech as FakeSpeechSetup

    private fun launch(body: (ActivityScenario<MainActivity>) -> Unit) {
        container = TestContainers.install(TestContainers.tinyPack, downloadStepMs = 100)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntilAtLeastOneExists(hasTestTag("home"), wait)
            body(scenario)
        }
    }

    private fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), wait)
    private fun waitForTag(tag: String) = compose.waitUntilAtLeastOneExists(hasTestTag(tag), wait)

    private fun openWhiteNights() {
        compose.onNodeWithTag("nav-Search").performClick()
        waitForTag("search-field")
        compose.onNodeWithTag("search-field").performTextInput("white nights")
        waitForTag("result-w-white-nights")
        compose.onNodeWithTag("result-w-white-nights").performClick()
        waitForTag("work")
    }

    private fun progress(whole: WholeState, parts: List<PartState>, requested: Boolean = true) =
        TranscriptProgress(white.id, parts, requested, 0, whole, known = true)

    private fun rest(state: PartState) = List(white.partCount - 1) { state }

    @Test fun makeTranscriptAsksForTheAudioFirstThenShowsTheSheetOnce() = launch {
        openWhiteNights()
        waitFor("No transcript yet")
        compose.onNodeWithTag("transcript-MAKE", useUnmergedTree = true).performScrollTo().performClick()
        // Nothing on the phone: the audio comes first.
        waitForTag("needs-audio")
        compose.onNodeWithText("Download the audio first").assertExists()
        compose.onNodeWithTag("needs-audio-download").performClick()
        // The download is under way: now a transcript can be asked for.
        compose.waitUntil(wait) { container.recordings.shelf.value.any { it.recording.id == white.id } }
        compose.onNodeWithTag("transcript-MAKE", useUnmergedTree = true).performScrollTo().performClick()
        waitForTag("make-sheet")
        compose.onNodeWithText("Make a transcript").assertExists()
        compose.onNode(hasText("Nothing leaves the phone", substring = true)).assertExists()
        compose.onNode(hasText("Tiny · 78 MB")).assertExists()
        compose.onNode(hasText("Base · 148 MB")).assertExists()
        compose.onNode(hasText("waits for Wi-Fi", substring = true)).assertExists()
        compose.onNodeWithTag("model-base").performClick()
        compose.onNodeWithTag("make-go").performScrollTo().performClick()
        compose.waitUntil(wait) { "make ${white.id}" in transcripts.asked }
        assertEquals(listOf("refresh", "choose base"), speech.asked)
        waitFor("Transcript waits for its turn")
        // The second time, no sheet.
        transcripts.set(progress(WholeState.None, List(white.partCount) { PartState.None() }, requested = false))
        waitFor("No transcript yet")
        compose.onNodeWithTag("transcript-MAKE", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(wait) { transcripts.asked.count { it == "make ${white.id}" } == 2 }
        compose.onAllNodesWithTag("make-sheet").assertCountEquals(0)
    }

    @Test fun everyStatusIsShownWithWhatCanBeDone() = launch { scenario ->
        openWhiteNights()
        waitFor("No transcript yet")
        compose.onNodeWithText("Add to My books").performScrollTo().performClick()
        waitFor("Remove from My books")
        speech.choose(SpeechModel.TINY, false)
        // Waiting for the model: downloading it, waiting for Wi-Fi, failed.
        transcripts.set(progress(WholeState.Queued(Wait.MODEL), List(white.partCount) { PartState.Queued(Wait.MODEL, 0) }))
        speech.downloadState.value = ModelDownload.Running(SpeechModel.TINY, 38_000_000)
        waitFor("Downloading the speech model · 38 MB of 78 MB")
        speech.downloadState.value = ModelDownload.Waiting(SpeechModel.TINY, forWifi = true)
        waitFor("The speech model waits for Wi-Fi")
        compose.onNodeWithTag("transcript-USE_MOBILE_DATA", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(wait) { "use mobile data" in speech.asked }
        speech.downloadState.value = ModelDownload.Failed(SpeechModel.TINY, io.github.andrepaim.libretto.speech.SpeechModelFailure.Kind.NO_SPACE)
        waitFor("The speech model could not be downloaded: the phone is full")
        compose.onNodeWithTag("transcript-RETRY_MODEL", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(wait) { "retry download" in speech.asked }
        // The other waits.
        transcripts.set(progress(WholeState.Queued(Wait.DOWNLOAD), List(white.partCount) { PartState.Queued(Wait.DOWNLOAD, 0) }))
        waitFor("Transcript waits for the audio to download")
        transcripts.set(progress(WholeState.Queued(Wait.STORAGE), List(white.partCount) { PartState.Queued(Wait.STORAGE, 0) }))
        waitFor("Transcript waits: the phone is full")
        // Being made, and stopped with a confirmation.
        transcripts.set(progress(WholeState.Running(0, 40), listOf(PartState.Running(40)) + rest(PartState.Queued(Wait.TURN, 0))).copy(percent = 40))
        waitFor("Making the transcript · Part 1 of ${white.partCount} · 40%")
        // The first part ready: the next is being made, and the count says so, with how long it takes once measured.
        transcripts.set(
            progress(WholeState.Running(1, 50), listOf(PartState.Done, PartState.Running(20)) + List(white.partCount - 2) { PartState.Queued(Wait.TURN, 0) })
                .copy(estimateMs = 6 * 60_000L),
        )
        waitFor("Making the transcript · Part 2 of ${white.partCount} · 20%")
        waitFor("About 6 minutes for this part")
        waitFor("1 of ${white.partCount} parts ready")
        transcripts.set(progress(WholeState.Running(0, 40), listOf(PartState.Running(40)) + rest(PartState.Queued(Wait.TURN, 0))).copy(percent = 40))
        waitFor("Making the transcript · Part 1 of ${white.partCount} · 40%")
        compose.onNodeWithTag("transcript-CANCEL", useUnmergedTree = true).performScrollTo().performClick()
        waitFor("Stop making the transcript?")
        compose.onNode(hasText("Stop") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        compose.waitUntil(wait) { "cancel ${white.id}" in transcripts.asked }
        waitFor("Transcript stopped at 40%")
        // Made: the label "Transcript", and Remove with a confirmation.
        transcripts.set(progress(WholeState.Done, List(white.partCount) { PartState.Done }, requested = false))
        waitFor("Transcript on this phone")
        compose.onAllNodesWithTag("label-TRANSCRIPT", useUnmergedTree = true).onFirst().assertExists()
        compose.onNodeWithTag("transcript-REMOVE", useUnmergedTree = true).performScrollTo().performClick()
        waitFor("Remove the transcript?")
        compose.onNode(hasText("Remove transcript") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        compose.waitUntil(wait) { "remove ${white.id}" in transcripts.asked }
        // Failed, with the part and the reason, and Try again.
        transcripts.set(progress(WholeState.Failed(listOf(0)), listOf(PartState.Failed(PartFailure(FailReason.DAMAGED_AUDIO, "x"), 0)) + rest(PartState.Done)))
        waitFor("Transcript failed: the audio of Part 1 cannot be decoded")
        compose.onNodeWithTag("transcript-TRY_AGAIN", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(wait) { "retry ${white.id}" in transcripts.asked }
        // My books shows the status too.
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("search")
        compose.onNodeWithTag("nav-MyBooks").performClick()
        waitForTag("my-books")
        waitFor("Transcript failed")
    }

    private fun madeInPart(): RecordingTranscript {
        val phrases = listOf(
            Phrase(0, 3_000, "It was a wonderful night, such a night as is only possible when we are young."),
            Phrase(3_200, 6_000, "The sky was so starry, so bright."),
            Phrase(9_000, 12_000, "Nastenka looked at me and laughed."),
        )
        val p0 = PartTranscript(white.id, 0, "part0.mp3", AudioIdentity(null, null), 60_000, libretto.core.transcript.SpeechModel("tiny", null), "en", null, 60_000, true, phrases)
        return RecordingTranscript.of(white.id, white.partCount, listOf(p0)) { null }
    }

    @Test fun characterNamesOpenWithoutSeekingAndRewindHidesThem() = launch { scenario ->
        openWhiteNights()
        compose.onNodeWithTag("work-primary").performScrollTo().performClick()
        waitForTag("player")
        transcripts.set(white.id, madeInPart())
        transcripts.set(progress(WholeState.Done, List(white.partCount) { PartState.Done }, requested = false))
        waitForTag("player-transcript")
        compose.onNodeWithTag("player-transcript").performScrollTo().performClick()
        waitForTag("para-0-2")
        scenario.onActivity { container.player.seekTo(0, 12_500); container.player.play() }
        val paragraph = compose.onNodeWithTag("para-0-2")
        compose.waitUntil(wait) {
            paragraph.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)
                ?.any { it.label.contains("Nastenka") && it.label.startsWith("Who is") } == true
        }
        val layouts = mutableListOf<TextLayoutResult>()
        paragraph.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val name = layouts.single().getBoundingBox(2).center
        paragraph.performTouchInput { click(name) }
        waitForTag("character-card")
        compose.onNodeWithText("Nastenka").assertExists()
        assertEquals(12_500L, container.player.state.value.positionMs)
        assertEquals(false, container.player.state.value.isPlaying)
        compose.onNodeWithTag("character-close").performClick()
        compose.waitUntil(wait) { container.player.state.value.isPlaying }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Characters").performClick()
        waitForTag("characters-page")
        compose.onNodeWithTag("characters-search").performTextInput("nAsT")
        compose.onNodeWithText("Nastenka").performClick()
        waitForTag("character-card")
        assertEquals(false, container.player.state.value.isPlaying)
        compose.onNodeWithTag("character-close").performClick()
        compose.waitUntil(wait) { container.player.state.value.isPlaying }
        compose.onNodeWithTag("characters-search").performTextInput("x")
        compose.onNodeWithText("No matching names").assertExists()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Nastenka").assertExists()
        scenario.onActivity { container.player.seekTo(0, 4_000) }
        waitForTag("characters-empty")
        compose.onNodeWithText("Nastenka").assertDoesNotExist()
    }

    @Test fun thePlayerLeadsToTheTranscriptPage() = launch { scenario ->
        openWhiteNights()
        compose.onNodeWithTag("work-primary").performScrollTo().performClick()
        waitForTag("player")
        waitForTag("player-make-transcript")
        compose.onNodeWithTag("player-more").performClick()
        waitForTag("menu-make-transcript")
        compose.onNodeWithTag("menu-make-transcript").performClick()
        // Nothing of it is on the phone: the download first, or not now.
        waitForTag("needs-audio")
        compose.onNodeWithText("Not now").performClick()
        compose.waitUntil(wait) { compose.onAllNodesWithTag("needs-audio").fetchSemanticsNodes().isEmpty() }
        // Being made: the Transcript button, the companion beside it once there is text, and the status.
        transcripts.set(white.id, madeInPart())
        transcripts.set(progress(WholeState.Running(1, 50), listOf(PartState.Done, PartState.Running(40)) + List(white.partCount - 2) { PartState.Queued(Wait.TURN, 0) }))
        waitForTag("player-transcript")
        compose.onAllNodesWithTag("companion-spark").onFirst().assertExists()
        compose.onNodeWithTag("player-transcript").performScrollTo().performClick()
        waitForTag("transcript")
        // Parts with their titles, what part 1 says, and part 2 being made.
        waitForTag("heading-0")
        compose.onNode(hasText("Nastenka looked at me", substring = true)).assertExists()
        scenario.onActivity { assertTrue(it.keepsScreenOn()) }
        compose.onNodeWithTag("gap-1").assertExists()
        compose.onNode(hasText("Part 2 · being made, 40%")).assertExists()
        // The phrase spoken is lit, and moves with the audio.
        container.player.seekTo(0, 4_000)
        compose.waitUntil(wait) { compose.onAllNodes(SemanticsMatcher.expectValue(LitPhrase, 1)).fetchSemanticsNodes().isNotEmpty() }
        container.player.seekTo(0, 10_000)
        compose.waitUntil(wait) { compose.onAllNodes(SemanticsMatcher.expectValue(LitPhrase, 2)).fetchSemanticsNodes().isNotEmpty() }
        // A tap on a paragraph moves the audio to the phrase tapped.
        compose.onNodeWithTag("para-0-0").performClick()
        compose.waitUntil(wait) { container.player.state.value.fileIndex == 0 && container.player.state.value.positionMs in setOf(0L, 3_200L, 9_000L) }
        // A drag stops following; Back to the voice returns.
        compose.onNodeWithTag("transcript-text").performTouchInput { swipeDown() }
        waitForTag("pill")
        compose.onNodeWithTag("pill").performClick()
        compose.waitUntil(wait) { compose.onAllNodesWithTag("pill").fetchSemanticsNodes().isEmpty() }
        // A long-press: Play from here and the companion's rows.
        compose.onNodeWithTag("para-0-2").performTouchInput { longClick() }
        waitForTag("phrase-menu")
        compose.onNodeWithTag("menu-play").assertExists()
        compose.onNodeWithTag("menu-explain").performClick()
        waitForTag("companion-sheet")
        assertTrue(true)
    }
}
