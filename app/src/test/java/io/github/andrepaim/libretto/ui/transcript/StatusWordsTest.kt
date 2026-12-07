package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The words a recording's transcript shows at each state, as the book page, the player, My books
 * and the notification say them: where things stand, what can be read now, and how long.
 */
class StatusWordsTest {
    private val titles = List(18) { i -> if (i == 1) "Mistress Mary Quite Contrary" else null }

    private fun progress(
        whole: WholeState,
        parts: List<PartState>,
        listening: Int? = null,
        estimateMs: Long? = null,
        requested: Boolean = whole !is WholeState.None && whole !is WholeState.Partly && whole != WholeState.Done,
    ) = TranscriptProgress("2", parts, requested, 0, whole, known = true, titles = titles.take(parts.size), listening = listening, estimateMs = estimateMs)

    private fun status(p: TranscriptProgress, download: ModelDownload = ModelDownload.None) = TranscriptStatus.of(p, download, SpeechModel.TINY)!!

    private fun head(p: TranscriptProgress, download: ModelDownload = ModelDownload.None) = StatusWords.head(status(p, download).line, XmlWords)
    private fun partLine(p: TranscriptProgress) = StatusWords.partLine(status(p).detail, XmlWords)
    private fun countLine(p: TranscriptProgress) = StatusWords.countLine(status(p).detail, XmlWords)

    private fun rest(n: Int, s: PartState = PartState.Queued(Wait.TURN, 0)) = List(n) { s }

    @Test fun nothingAskedFor() {
        val p = progress(WholeState.None, rest(18, PartState.None()))
        assertEquals("No transcript yet", head(p))
        assertNull(partLine(p))
        assertNull(countLine(p))
    }

    @Test fun waitingForADownloadForTheModelOrForItsTurn() {
        val audio = progress(WholeState.Queued(Wait.DOWNLOAD), rest(18, PartState.Queued(Wait.DOWNLOAD, 0)))
        assertEquals("Transcript waits for the audio to download", head(audio))
        assertNull(countLine(audio))
        val model = progress(WholeState.Queued(Wait.MODEL), rest(18, PartState.Queued(Wait.MODEL, 0)))
        assertEquals("Waiting for the speech model", head(model))
        assertEquals("Downloading the speech model · 39 MB of 78 MB", head(model, ModelDownload.Running(SpeechModel.TINY, SpeechModel.TINY.bytes / 2)))
        val turn = progress(WholeState.Queued(Wait.TURN), rest(18))
        assertEquals("Transcript waits for its turn", head(turn))
        // A made part that could not be read (issue #92): said so, not "its turn".
        val unreadable = progress(WholeState.Queued(Wait.UNREADABLE), rest(18, PartState.Queued(Wait.UNREADABLE, 0)))
        assertEquals("Transcript could not be read from the phone", head(unreadable))
        // Waiting with parts made: how many, and that the one listened to can be read.
        val after = progress(WholeState.Queued(Wait.TURN), listOf(PartState.Done, PartState.Done) + rest(16), listening = 1)
        assertEquals("Part 2 can be read now · 2 of 18 parts ready", countLine(after))
    }

    @Test fun theFirstWindowMadeCanBeReadAtOnce() {
        val p = progress(WholeState.Running(0, 1), listOf(PartState.Running(17)) + rest(17), listening = 0)
        assertEquals("Making the transcript · Part 1 of 18 · 17%", head(p))
        // No measurement yet: no estimate; Part 1 has no title.
        assertNull(partLine(p))
        assertEquals("Part 1 can be read now", countLine(p))
        assertEquals(0.17f, status(p).progress!!, 0.001f)
    }

    @Test fun theFirstPartReady() {
        val p = progress(WholeState.Running(1, 8), listOf(PartState.Done, PartState.Running(40)) + rest(16), listening = 0, estimateMs = 5 * 60_000 + 50_000)
        assertEquals("Making the transcript · Part 2 of 18 · 40%", head(p))
        assertEquals("“Mistress Mary Quite Contrary” · about 6 minutes for this part", partLine(p))
        assertEquals("Part 1 can be read now · 1 of 18 parts ready", countLine(p))
        // Listening elsewhere, to a part with no text yet: nothing is said to be readable.
        val elsewhere = progress(WholeState.Running(1, 8), listOf(PartState.Done, PartState.Running(40)) + rest(16), listening = 9)
        assertEquals("1 of 18 parts ready", countLine(elsewhere))
    }

    @Test fun theEstimateAloneAndInHours() {
        val p = progress(WholeState.Running(0, 1), listOf(PartState.Running(5)) + rest(17), estimateMs = 20_000)
        assertEquals("Less than a minute for this part", partLine(p))
        val hour = progress(WholeState.Running(0, 1), listOf(PartState.Running(5)) + rest(17), estimateMs = 70 * 60_000)
        assertEquals("About an hour for this part", partLine(hour))
        val hours = progress(WholeState.Running(0, 1), listOf(PartState.Running(5)) + rest(17), estimateMs = 3 * 3_600_000L)
        assertEquals("About 3 hours for this part", partLine(hours))
        val minute = progress(WholeState.Running(0, 1), listOf(PartState.Running(5)) + rest(17), estimateMs = 70_000)
        assertEquals("About a minute for this part", partLine(minute))
    }

    @Test fun severalReadyWithOneFailed() {
        val failed = PartState.Failed(PartFailure(FailReason.DAMAGED_AUDIO, "x"), 0)
        val p = progress(WholeState.Running(4, 20), rest(3, PartState.Done) + failed + PartState.Running(10) + rest(13), listening = 4)
        assertEquals("Making the transcript · Part 5 of 18 · 10%", head(p))
        assertEquals("Part 5 can be read now · 3 of 18 parts ready · 1 failed", countLine(p))
        // Everything else made: the failure is the head, and the count says the rest.
        val end = progress(WholeState.Failed(listOf(3)), rest(3, PartState.Done) + failed + rest(14, PartState.Done))
        assertEquals("Transcript failed: the audio of Part 4 cannot be decoded", head(end))
        assertEquals("17 of 18 parts ready", countLine(end))
        val two = progress(WholeState.Failed(listOf(3, 5)), rest(3, PartState.Done) + failed + PartState.Done + failed + rest(12, PartState.Done))
        assertEquals("16 of 18 parts ready · 2 failed", countLine(two))
    }

    @Test fun stoppedSaysHowMuchIsReady() {
        val p = progress(WholeState.Partly(12), rest(2, PartState.Done) + PartState.Partly(30) + rest(15, PartState.None()), listening = 2)
        assertEquals("Transcript stopped at 12%", head(p))
        assertEquals("Part 3 can be read now · 2 of 18 parts ready", countLine(p))
    }

    @Test fun allReady() {
        val p = progress(WholeState.Done, rest(18, PartState.Done), listening = 3)
        assertEquals("Transcript on this phone", head(p))
        assertNull(partLine(p))
        assertNull(countLine(p))
    }

    @Test fun aRecordingOfOnePartIsNotCountedInParts() {
        val p = progress(WholeState.Running(0, 40), listOf(PartState.Running(40)), listening = 0)
        assertEquals("Making the transcript · 40%", head(p))
        assertEquals("Part 1 can be read now", countLine(p))
    }

    @Test fun theNotification() {
        val first = progress(WholeState.Running(0, 1), listOf(PartState.Running(17)) + rest(17), listening = 0)
        assertEquals("Making the transcript · Part 1 of 18 · 17%", StatusWords.notification(first, XmlWords))
        val one = progress(WholeState.Running(1, 8), listOf(PartState.Done, PartState.Running(40)) + rest(16), estimateMs = 6 * 60_000)
        assertEquals("Part 1 is ready to read · making Part 2 of 18 · 40%", StatusWords.notification(one, XmlWords))
        assertEquals("About 6 minutes for this part", StatusWords.notificationMore(one, XmlWords))
        val three = progress(WholeState.Running(4, 20), rest(3, PartState.Done) + PartState.Queued(Wait.TURN, 0) + PartState.Running(10) + rest(13))
        assertEquals("3 of 18 parts ready to read · making Part 5 of 18 · 10%", StatusWords.notification(three, XmlWords))
        assertNull(StatusWords.notificationMore(three, XmlWords))
        val single = progress(WholeState.Running(0, 40), listOf(PartState.Running(40)))
        assertEquals("Making the transcript · 40%", StatusWords.notification(single, XmlWords))
    }

    @Test fun theTranscriptPagesLinesForPartsNotMade() {
        assertEquals("Part 3 · being made, 40%", StatusWords.gap(2, PartGap.Making(40), XmlWords))
        assertEquals("Part 3 · being made, 40% · about 6 minutes for this part", StatusWords.gap(2, PartGap.Making(40, Estimate6), XmlWords))
        assertEquals("Part 4 · waits for its turn", StatusWords.gap(3, PartGap.Waits(0, Wait.TURN), XmlWords))
        assertEquals("Part 4 · waits for the speech model", StatusWords.gap(3, PartGap.Waits(0, Wait.MODEL), XmlWords))
        assertEquals("Part 4 · waits: the phone is full", StatusWords.gap(3, PartGap.Waits(0, Wait.STORAGE), XmlWords))
        assertEquals("Part 4 · could not be read from the phone", StatusWords.gap(3, PartGap.Waits(0, Wait.UNREADABLE), XmlWords))
        assertEquals("Part 4 · waiting, 30% made", StatusWords.gap(3, PartGap.Waits(30, Wait.TURN), XmlWords))
        assertEquals("Part 5 · waits for its audio", StatusWords.gap(4, PartGap.WaitsForAudio, XmlWords))
        assertEquals("Part 6 · 30% made, stopped", StatusWords.gap(5, PartGap.Stopped(30), XmlWords))
        assertEquals("Part 7 · the transcript failed", StatusWords.gap(6, PartGap.Failed, XmlWords))
        assertEquals("Part 8 has no transcript yet", StatusWords.gap(7, PartGap.None, XmlWords))
        assertEquals("Part 9 · made from other audio, so not shown", StatusWords.gap(8, PartGap.OtherAudio, XmlWords))
    }

    private val Estimate6 = io.github.andrepaim.libretto.transcripts.Estimate.Minutes(6)
}
