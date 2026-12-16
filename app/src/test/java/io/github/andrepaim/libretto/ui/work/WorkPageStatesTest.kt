package io.github.andrepaim.libretto.ui.work

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.library.LibraryWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one book page: every state of a recording's download as the work page offers it (those the
 * build's book page had: Checking, the mobile-data question, waiting for Wi-Fi, paused, stopped by
 * a problem), Read for a read-along recording, and a work known only from the shelf.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkPageStatesTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
    private fun entry(audio: AudioOnPhone) = ShelfEntry(alice.recordings[0], alice.summary, audio, 0, null)

    @Test fun completeBookRequestsOnlyMissingAudio() {
        fun complete(audio: AudioOnPhone): Boolean {
            val e = entry(audio)
            return RecordingRow(e.recording, e, true, emptyList(), null, actionsFor(e)).canComplete
        }
        assertEquals(true, complete(AudioOnPhone.Streams))
        assertEquals(true, complete(AudioOnPhone.Paused(2, 12, 20, 100)))
        assertEquals(false, complete(AudioOnPhone.Downloading(1, 12, 10, 100)))
        assertEquals(false, complete(AudioOnPhone.Downloaded))
    }

    @Test fun eachDownloadStateOffersItsActions() {
        val r = RecordingAction.REMOVE
        assertEquals("nothing is offered while the phone is looked at", listOf(r), actionsFor(entry(AudioOnPhone.Checking)))
        assertEquals(listOf(RecordingAction.PAUSE, RecordingAction.CANCEL, r), actionsFor(entry(AudioOnPhone.Downloading(1, 12, 10, 100))))
        assertEquals(listOf(RecordingAction.USE_MOBILE_DATA, RecordingAction.PAUSE, RecordingAction.CANCEL, r), actionsFor(entry(AudioOnPhone.Waiting(true, 0, 12, 0, 100))))
        assertEquals(listOf(RecordingAction.PAUSE, RecordingAction.CANCEL, r), actionsFor(entry(AudioOnPhone.Waiting(false, 0, 12, 0, 100))))
        assertEquals(listOf(RecordingAction.USE_MOBILE_DATA, RecordingAction.WAIT_FOR_WIFI, r), actionsFor(entry(AudioOnPhone.AskMobileData(100, 0, 12))))
        assertEquals(listOf(RecordingAction.CONTINUE, RecordingAction.DELETE_AUDIO, r), actionsFor(entry(AudioOnPhone.Paused(2, 12, 20, 100))))
        assertEquals(listOf(RecordingAction.TRY_AGAIN, RecordingAction.DELETE_AUDIO, r), actionsFor(entry(AudioOnPhone.Failed(AudioProblem.CONNECTION, true, 2, 12))))
        assertEquals("trying again cannot help", listOf(r), actionsFor(entry(AudioOnPhone.Failed(AudioProblem.NOT_THE_AUDIO, false, 0, 12))))
        assertEquals(listOf(RecordingAction.DELETE_AUDIO, r), actionsFor(entry(AudioOnPhone.Downloaded)))
    }

    @Test fun aRecordingThatCannotStreamSaysSoAndOffersNoDownloadThatWouldFail() {
        val unlisted = entry(AudioOnPhone.Streams).copy(listed = false, canStream = false)
        assertEquals("No longer in the catalog · not downloaded, so it cannot play", LibraryWords.audioLine(unlisted))
        assertEquals(listOf(RecordingAction.REMOVE), actionsFor(unlisted))
        val partly = entry(AudioOnPhone.Paused(2, 12, 20, 100)).copy(listed = false, canStream = false)
        assertEquals("No longer in the catalog · 2 of 12 parts on this phone; the others cannot play", LibraryWords.audioLine(partly))
        assertEquals(listOf(RecordingAction.DELETE_AUDIO, RecordingAction.REMOVE), actionsFor(partly))
        val whole = entry(AudioOnPhone.Downloaded).copy(listed = false, canStream = false)
        assertEquals("No longer in the catalog · On this phone · 41 MB", LibraryWords.audioLine(whole.copy(bytesOnPhone = 41_000_000)))
        // Listed, but where its files are is not known: it cannot stream or download.
        val noAddress = entry(AudioOnPhone.Streams).copy(canStream = false)
        assertEquals("Not downloaded · where its files are is not known, so it cannot stream", LibraryWords.audioLine(noAddress))
        assertEquals(listOf(RecordingAction.REMOVE), actionsFor(noAddress))
        // One that streams says so.
        assertEquals("Not downloaded · streams", LibraryWords.audioLine(entry(AudioOnPhone.Streams)))
        assertEquals("Streams · 2 of 12 parts downloaded", LibraryWords.audioLine(entry(AudioOnPhone.Paused(2, 12, 20, 100))))
    }

    @Test fun eachDownloadStateIsWorded() {
        assertEquals("Looking at what is on this phone", LibraryWords.audioLine(AudioOnPhone.Checking, 0))
        assertEquals("On mobile data: download 9.6 MB now?", LibraryWords.audioLine(AudioOnPhone.AskMobileData(9_600_000, 0, 12), 0))
        assertEquals("Download stopped: where its files are is not known", LibraryWords.audioLine(AudioOnPhone.Failed(AudioProblem.NO_ADDRESS, false, 0, 4), 0))
    }

    @Test fun cancelKeepsWhatIsCheckedDeleteDeletesAndTheMobileDataQuestionIsAnswered() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val calls = mutableListOf<String>()
        val library = object : io.github.andrepaim.libretto.library.Library by FakeLibrary(backgroundScope) {
            override fun cancelDownload(recordingId: String) { calls += "cancel" }
            override fun deleteAudio(recordingId: String) { calls += "delete" }
            override fun answerMobileData(recordingId: String, allow: Boolean) { calls += "mobile $allow" }
        }
        val rec = alice.recordings[0]
        for (a in listOf(RecordingAction.CANCEL, RecordingAction.DELETE_AUDIO, RecordingAction.USE_MOBILE_DATA, RecordingAction.WAIT_FOR_WIFI)) library.act(a, rec, alice.summary)
        assertEquals(listOf("cancel", "delete", "mobile true", "mobile false"), calls)
    }

    private fun TestScope.settle() {
        advanceTimeBy(1)
        runCurrent()
    }

    @Test fun aReadAlongRecordingOffersReadAndOpensItAnAudioOnlyOneDoesNot() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val library = FakeLibrary(backgroundScope)
        val vm = WorkViewModel(FakeCatalog(backgroundScope, searchDelayMs = 0), library)
        vm.show("w-alice")
        settle()
        val ready = vm.state.value as WorkUiState.Ready
        assertTrue("Reader A is read-along ready", ready.canRead)
        assertTrue(vm.read())
        settle()
        assertEquals(alice.recordings[0].id, library.opened.value)
        vm.select(alice.recordings[2].id)
        settle()
        assertFalse((vm.state.value as WorkUiState.Ready).canRead)
        assertFalse(vm.read())
    }

    @Test fun aWorkTheCatalogDoesNotHaveIsShownFromTheShelf() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val library = FakeLibrary(backgroundScope)
        val lone = WorkSummary("recording:70001", "Short Pieces", "An Author", "Author", "en", 1, 60_000, 60_000, Offers.AUDIO_ONLY)
        val rec = alice.recordings[2].copy(id = "70001", workId = lone.id)
        library.add(rec, lone)
        val vm = WorkViewModel(FakeCatalog(backgroundScope, searchDelayMs = 0), library)
        vm.show(lone.id)
        settle()
        val ready = vm.state.value as WorkUiState.Ready
        assertEquals("Short Pieces", ready.work.title)
        assertEquals(listOf("70001"), ready.rows.map { it.recording.id })
        assertTrue(ready.rows.single().entry != null)
    }
}
