package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.fake.FakeSpeechSetup
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Make transcript" from any screen: the download first, the sheet the first time, then straight to the queue. */
class MakeTranscriptViewModelTest {
    private val transcripts = FakeTranscripts()
    private val downloads = ArrayList<String>()

    private fun vm(speech: FakeSpeechSetup) = MakeTranscriptViewModel(transcripts, speech, { downloads += it })

    @Test fun withNoAudioOnThePhoneTheDownloadComesFirst() {
        val vm = vm(FakeSpeechSetup())
        vm.make("2", audioReady = false)
        assertEquals(MakeAsk.NeedsAudio("2"), vm.ask.value)
        vm.downloadAudio()
        assertEquals(listOf("2"), downloads)
        assertNull(vm.ask.value)
        assertEquals(emptyList<String>(), transcripts.asked)
    }

    @Test fun aChangedFileOnThePhoneIsAudioEnoughThoughTheDownloadDoesNotCountIt() {
        // Issue #93: the download's state counts only checked files; the transcript's status knows
        // the files the player plays, a changed one among them.
        val vm = vm(FakeSpeechSetup(chosen = SpeechModel.TINY))
        transcripts.set(TranscriptProgress("2", known = true, audioOnPhone = true))
        vm.make("2", audioReady = false)
        assertNull(vm.ask.value)
        assertEquals(listOf("make 2"), transcripts.asked)
        assertEquals(emptyList<String>(), downloads)
    }

    @Test fun theFirstTimeTheSheetOffersTheModelsThenMakes() {
        val speech = FakeSpeechSetup()
        val vm = vm(speech)
        vm.make("2", audioReady = true)
        assertEquals(MakeAsk.Sheet("2", null, SpeechModel.TINY, mobileData = false), vm.ask.value)
        vm.pick(SpeechModel.BASE)
        vm.setMobileData(true)
        vm.goAhead()
        assertNull(vm.ask.value)
        assertEquals(listOf("refresh", "choose base on mobile data"), speech.asked)
        assertEquals(listOf("make 2"), transcripts.asked)
        // Once a model is chosen, Make transcript goes straight to the queue.
        vm.make("3", audioReady = true, focus = 4)
        assertNull(vm.ask.value)
        assertEquals(listOf("make 2", "make 3 from 4"), transcripts.asked)
    }

    @Test fun aModelAlreadyOnThePhoneIsTheOneOffered() {
        val vm = vm(FakeSpeechSetup(onPhone = setOf("base")))
        vm.make("2", audioReady = true)
        assertEquals(SpeechModel.BASE, (vm.ask.value as MakeAsk.Sheet).model)
        vm.dismiss()
        assertNull(vm.ask.value)
        assertEquals(emptyList<String>(), transcripts.asked)
    }

    @Test fun eachActionReachesTheQueueOrTheModel() {
        val speech = FakeSpeechSetup(chosen = SpeechModel.TINY)
        speech.downloadState.value = ModelDownload.Failed(SpeechModel.TINY, io.github.andrepaim.libretto.speech.SpeechModelFailure.Kind.BUSY)
        val vm = vm(speech)
        vm.act("2", TranscriptAction.CANCEL, true)
        vm.act("2", TranscriptAction.TRY_AGAIN, true)
        vm.act("2", TranscriptAction.REMOVE, true)
        vm.act("2", TranscriptAction.GO_ON, true)
        vm.act("2", TranscriptAction.RETRY_MODEL, true)
        vm.act("2", TranscriptAction.USE_MOBILE_DATA, true)
        assertEquals(listOf("cancel 2", "retry 2", "remove 2", "make 2"), transcripts.asked)
        assertEquals(listOf("retry download", "use mobile data"), speech.asked)
        vm.act("2", TranscriptAction.CHOOSE_MODEL, true)
        assertEquals("2", (vm.ask.value as MakeAsk.Sheet).recordingId)
    }

    @Test fun theStatusFollowsTheQueueAndTheModel() = runBlocking {
        val speech = FakeSpeechSetup(chosen = SpeechModel.TINY)
        val vm = vm(speech)
        transcripts.set(TranscriptProgress("2", requested = true, whole = WholeState.Queued(Wait.MODEL), known = true))
        speech.downloadState.value = ModelDownload.Waiting(SpeechModel.TINY, forWifi = true)
        assertEquals(StatusLine.ModelWaits(true), vm.status("2").first()!!.line)
    }
}
