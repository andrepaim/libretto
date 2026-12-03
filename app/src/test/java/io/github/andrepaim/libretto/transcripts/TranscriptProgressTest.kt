package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.QueuedRecording
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** What the screens are told of a recording's transcript, per part and as a whole. */
class TranscriptProgressTest {
    private val info = RecordingInfo(
        "90001", "Book", listOf("Author"), emptyList(),
        (0 until 4).map { PartInfo("$it.mp3", if (it == 1) "Mistress Mary Quite Contrary" else null, "https://archive.test/$it.mp3", 10_000) },
    )
    private val id = AudioIdentity(10, "a".repeat(40))
    private val here = AudioOnPhone(File("x.mp3"), id)

    private fun t(part: Int, through: Long, complete: Boolean = false): PartTranscript {
        val begun = PartTranscript.begin("90001", part, "$part.mp3", id, SpeechModel("base", null), "en")
            .withWindow(listOf(Phrase(0, 500, "Hello.")), through, 10_000)
        return if (complete) begun.finished(null) else begun
    }

    private fun of(
        found: List<PartTranscript>,
        onPhone: List<AudioOnPhone?> = List(4) { here },
        queued: QueuedRecording? = null,
        running: Pair<Int, Long>? = null,
        blocked: Wait? = null,
        listening: Int? = null,
        pace: Pace = Pace.NONE,
    ) = TranscriptProgress.of("90001", info, RecordingTranscript.of("90001", 4, found) { onPhone.getOrNull(it)?.identity }, onPhone, queued, running, blocked, listening, pace)

    @Test fun nothingAskedNothingMade() {
        val p = of(emptyList())
        assertEquals(List(4) { PartState.None() }, p.parts)
        assertEquals(WholeState.None, p.whole)
        assertEquals(0, p.percent)
        assertEquals(false, p.requested)
        assertEquals(true, p.known)
    }

    @Test fun runningAndQueued() {
        val q = QueuedRecording("90001", 1)
        val p = of(listOf(t(0, 10_000, complete = true), t(1, 3_000)), onPhone = listOf(here, here, here, null), queued = q, running = 1 to 4_000L)
        assertEquals(listOf(PartState.Done, PartState.Running(40), PartState.Queued(Wait.TURN, 0), PartState.Queued(Wait.DOWNLOAD, 0)), p.parts)
        assertEquals(WholeState.Running(1, 35), p.whole)
        assertEquals(35, p.percent)
    }

    @Test fun waitingForAModelAndForDownloads() {
        val q = QueuedRecording("90001", 0)
        assertEquals(WholeState.Queued(Wait.MODEL), of(emptyList(), queued = q, blocked = Wait.MODEL).whole)
        assertEquals(WholeState.Queued(Wait.DOWNLOAD), of(emptyList(), onPhone = List(4) { null }, queued = q).whole)
        // One part waits its turn while another waits for its download: its turn is what shows.
        assertEquals(WholeState.Queued(Wait.TURN), of(emptyList(), onPhone = listOf(null, here, null, null), queued = q).whole)
    }

    @Test fun failedPartsAndPartlyMade() {
        val f = PartFailure(FailReason.DAMAGED_AUDIO, "Cannot be decoded.")
        val q = QueuedRecording("90001", 0, failed = mapOf(2 to f))
        val made = (0 until 4).filter { it != 2 }.map { t(it, 10_000, complete = true) } + t(2, 5_000)
        val p = of(made, queued = q)
        assertEquals(PartState.Failed(f, 50), p.parts[2])
        assertEquals(WholeState.Failed(listOf(2)), p.whole)
        // Cancelled: the same transcripts are "made in part".
        val cancelled = of(made)
        assertEquals(PartState.Partly(50), cancelled.parts[2])
        assertEquals(WholeState.Partly(87), cancelled.whole)
    }

    @Test fun allDone() {
        val p = of((0 until 4).map { t(it, 10_000, complete = true) }, onPhone = List(4) { null })
        assertEquals(List(4) { PartState.Done }, p.parts)
        assertEquals(WholeState.Done, p.whole)
        assertEquals(100, p.percent)
    }

    @Test fun aTranscriptOfOtherAudioIsNoTranscript() {
        val other = AudioOnPhone(File("x.mp3"), AudioIdentity(10, "b".repeat(40)))
        val p = of(listOf(t(0, 10_000, complete = true)), onPhone = listOf(other, here, here, here))
        assertEquals(PartState.None(otherAudio = true), p.parts[0])
        assertEquals(WholeState.None, p.whole)
    }

    @Test fun theTitlesTheCountsAndThePartListenedTo() {
        val f = PartFailure(FailReason.DAMAGED_AUDIO, "Cannot be decoded.")
        val q = QueuedRecording("90001", 1, failed = mapOf(3 to f))
        val p = of(listOf(t(0, 10_000, complete = true), t(1, 3_000)), queued = q, running = 1 to 4_000L, listening = 1)
        assertEquals(listOf(null, "Mistress Mary Quite Contrary", null, null), p.titles)
        assertEquals(1, p.ready)
        assertEquals(1, p.failed)
        assertEquals(4, p.partCount)
        assertEquals(1, p.listening)
        // What can be read is what has text kept, not how far the recogniser has heard.
        assertEquals(listOf(true, true, false, false), p.readable)
        val heardOnly = of(emptyList(), queued = q, running = 1 to 4_000L)
        assertEquals(PartState.Running(40), heardOnly.parts[1])
        assertEquals(false, heardOnly.canRead(1))
        // Not being listened to: no part is.
        assertEquals(null, of(emptyList()).listening)
    }

    @Test fun theEstimateIsThePartsAudioLeftAtTheMeasuredPace() {
        val q = QueuedRecording("90001", 1)
        val made = listOf(t(0, 10_000, complete = true), t(1, 3_000))
        // Nothing measured yet: no estimate.
        assertEquals(null, of(made, queued = q, running = 1 to 4_000L).estimateMs)
        // Half a minute of work for each minute of audio, six seconds left of the part.
        val pace = Pace.NONE.plus(120_000, 60_000)
        assertEquals(3_000L, of(made, queued = q, running = 1 to 4_000L, pace = pace).estimateMs)
        // Nothing is being made: nothing to estimate.
        assertEquals(null, of(made, queued = q, pace = pace).estimateMs)
    }
}
