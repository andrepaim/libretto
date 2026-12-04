package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.CANCEL
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.CHOOSE_MODEL
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.GO_ON
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.MAKE
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.REMOVE
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.RETRY_MODEL
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.TRY_AGAIN
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction.USE_MOBILE_DATA
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/** Every state a recording's transcript shows, its words' kind, what can be done, and the label. */
class TranscriptStatusTest {
    private fun progress(whole: WholeState, parts: List<PartState> = listOf(PartState.None()), requested: Boolean = whole !is WholeState.None && whole !is WholeState.Partly && whole != WholeState.Done) =
        TranscriptProgress("2", parts, requested, 0, whole, known = true)

    private fun of(p: TranscriptProgress, download: ModelDownload = ModelDownload.None, chosen: SpeechModel? = SpeechModel.TINY) = TranscriptStatus.of(p, download, chosen)!!

    @Test fun notKnownYetShowsNothing() {
        assertNull(TranscriptStatus.of(TranscriptProgress("2"), ModelDownload.None, null))
    }

    @Test fun notMadeOffersMake() {
        val s = of(progress(WholeState.None))
        assertEquals(StatusLine.NotMade, s.line)
        assertEquals(listOf(MAKE), s.actions)
        assertFalse(s.hasText)
        assertEquals(listOf(Label.AUDIO_ONLY), s.labels(Offers.AUDIO_ONLY))
    }

    @Test fun waitingForTheModelSaysWhatTheDownloadIsDoing() {
        val p = progress(WholeState.Queued(Wait.MODEL), listOf(PartState.Queued(Wait.MODEL, 0)))
        val running = of(p, ModelDownload.Running(SpeechModel.TINY, SpeechModel.TINY.bytes / 2))
        assertEquals(StatusLine.ModelDownloading(SpeechModel.TINY.bytes / 2, SpeechModel.TINY.bytes), running.line)
        assertEquals(listOf(CANCEL), running.actions)
        assertEquals(0.5f, running.progress!!, 0.01f)
        assertEquals(StatusLine.ModelWaits(true), of(p, ModelDownload.Waiting(SpeechModel.TINY, true)).line)
        assertEquals(listOf(USE_MOBILE_DATA, CANCEL), of(p, ModelDownload.Waiting(SpeechModel.TINY, true)).actions)
        assertEquals(listOf(CANCEL), of(p, ModelDownload.Waiting(SpeechModel.TINY, false)).actions)
        val failed = of(p, ModelDownload.Failed(SpeechModel.BASE, SpeechModelFailure.Kind.NO_SPACE))
        assertEquals(StatusLine.ModelFailed(SpeechModelFailure.Kind.NO_SPACE), failed.line)
        assertEquals(listOf(RETRY_MODEL, CANCEL), failed.actions)
        assertEquals(StatusLine.WaitsForModel, of(p).line)
        // The model was deleted: none is chosen, and the person is asked to choose one.
        val none = of(p, chosen = null)
        assertEquals(StatusLine.ModelNotChosen, none.line)
        assertEquals(listOf(CHOOSE_MODEL, CANCEL), none.actions)
    }

    @Test fun theOtherWaits() {
        assertEquals(StatusLine.WaitsForAudio, of(progress(WholeState.Queued(Wait.DOWNLOAD))).line)
        assertEquals(StatusLine.WaitsForTurn, of(progress(WholeState.Queued(Wait.TURN))).line)
        val room = of(progress(WholeState.Queued(Wait.STORAGE)))
        assertEquals(StatusLine.WaitsForRoom, room.line)
        assertEquals(listOf(TRY_AGAIN, CANCEL), room.actions)
        assertTrue(room.requested)
    }

    @Test fun beingMadeShowsItsPercentAndCancel() {
        val s = of(progress(WholeState.Running(0, 40), listOf(PartState.Running(40), PartState.Queued(Wait.TURN, 0))))
        assertEquals(StatusLine.Making(0, 2, 40), s.line)
        assertEquals(listOf(CANCEL), s.actions)
        assertEquals(0.4f, s.progress!!, 0.001f)
        assertTrue(s.hasText)
        assertEquals(listOf(Label.TRANSCRIPT), s.labels(Offers.AUDIO_ONLY))
    }

    @Test fun stoppedGoesOnOrIsRemoved() {
        val s = of(progress(WholeState.Partly(30), listOf(PartState.Partly(30))))
        assertEquals(StatusLine.Stopped(30), s.line)
        assertEquals(listOf(GO_ON, REMOVE), s.actions)
        assertFalse(s.requested)
    }

    @Test fun madeIsRemoved() {
        val s = of(progress(WholeState.Done, listOf(PartState.Done)))
        assertEquals(StatusLine.Made, s.line)
        assertEquals(listOf(REMOVE), s.actions)
        // A prepared recording keeps its own label.
        assertEquals(listOf(Label.READ_ALONG_READY), s.labels(Offers(readAlong = true)))
    }

    @Test fun failedNamesThePartAndTheReason() {
        val parts = listOf(PartState.Done, PartState.Failed(PartFailure(FailReason.DAMAGED_AUDIO, "cannot decode"), 0))
        val s = of(progress(WholeState.Failed(listOf(1)), parts))
        assertEquals(StatusLine.Failed(1, FailReason.DAMAGED_AUDIO), s.line)
        assertEquals(listOf(TRY_AGAIN, CANCEL, REMOVE), s.actions)
        val nothing = of(progress(WholeState.Failed(listOf(0)), listOf(PartState.Failed(PartFailure(FailReason.RECOGNISER, "x"), 0))))
        assertEquals(listOf(TRY_AGAIN, CANCEL), nothing.actions)
    }

    @Test fun audioReadyWhenSomeIsOnThePhoneOrOnItsWay() {
        assertTrue(TranscriptStatus.audioReady(DownloadState.Downloaded))
        assertTrue(TranscriptStatus.audioReady(DownloadState.Downloading(0, 2, 0, 10)))
        assertTrue(TranscriptStatus.audioReady(DownloadState.Partly(1, 2, 5, 10, null)))
        assertFalse(TranscriptStatus.audioReady(DownloadState.Partly(0, 2, 0, 10, null)))
        assertFalse(TranscriptStatus.audioReady(DownloadState.NotDownloaded))
        assertFalse(TranscriptStatus.audioReady(null as io.github.andrepaim.libretto.library.ShelfEntry?))
    }

    /**
     * Thirty seconds of a two-hour part recognised and kept, then stopped: the part rounds down to
     * 0%, so `hasText` (from the percentages) is false while `readable` says its text is on the
     * phone, and the player offers "Make transcript" instead of the Transcript button.
     */
    @Ignore("issue pending: Saved transcript text is hidden when its progress rounds to 0%")
    @Test fun aStoppedPartWithSavedPhrasesHasTextAtZeroPercent() {
        val p = progress(WholeState.Partly(0), listOf(PartState.Partly(0))).copy(readable = listOf(true))
        assertTrue(p.canRead(0))
        val s = of(p)
        assertEquals(StatusLine.Stopped(0), s.line)
        assertTrue("its saved phrases can be read", s.hasText)
    }
}
