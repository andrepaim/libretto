package io.github.andrepaim.libretto.transcripts

import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import libretto.core.transcript.QueuedRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Each ordering rule of the queue, on its own. */
class QueueOrderTest {
    @Test fun theFocusThenTheLaterPartsThenTheEarlierOnesFromTheFirst() {
        assertEquals(listOf(2, 3, 4, 0, 1), QueueOrder.parts(5, 2))
        assertEquals(listOf(0, 1, 2), QueueOrder.parts(3, 0))
        assertEquals(listOf(2, 0, 1), QueueOrder.parts(3, 2))
        // A focus outside the recording is its nearest part.
        assertEquals(listOf(2, 0, 1), QueueOrder.parts(3, 9))
        assertEquals(listOf(0, 1), QueueOrder.parts(2, -1))
        assertEquals(emptyList<Int>(), QueueOrder.parts(0, 0))
    }

    private val a = QueuedRecording("A", 0)
    private val b = QueuedRecording("B", 1)
    private val c = QueuedRecording("C", 0)

    @Test fun theRecordingListenedToFirstThenTheOrderAskedFor() {
        assertEquals(listOf(a, b, c), QueueOrder.recordings(listOf(a, b, c), null))
        assertEquals(listOf(c, a, b), QueueOrder.recordings(listOf(a, b, c), "C"))
        assertEquals(listOf(a, b, c), QueueOrder.recordings(listOf(a, b, c), "not queued"))
    }

    @Test fun theNextTaskIsTheFirstThatCanRun() {
        val counts = mapOf("A" to 2, "B" to 3, "C" to 1)
        // Everything can run: the first part of the first recording.
        assertEquals(TranscriptTask("A", 0), QueueOrder.next(listOf(a, b), null, counts::get) { _, _ -> true })
        // Listening to B: B's focus.
        assertEquals(TranscriptTask("B", 1), QueueOrder.next(listOf(a, b), "B", counts::get) { _, _ -> true })
        // B's focus not on the phone: the part after it.
        assertEquals(TranscriptTask("B", 2), QueueOrder.next(listOf(a, b), "B", counts::get) { r, p -> !(r.id == "B" && p == 1) })
        // Nothing of B can run: on to A.
        assertEquals(TranscriptTask("A", 0), QueueOrder.next(listOf(a, b), "B", counts::get) { r, _ -> r.id != "B" })
        // A failed part is passed over.
        val failed = a.copy(failed = mapOf(0 to PartFailure(FailReason.DAMAGED_AUDIO, "x")))
        assertEquals(TranscriptTask("A", 1), QueueOrder.next(listOf(failed), null, counts::get) { _, _ -> true })
        // A recording not known yet waits.
        assertEquals(TranscriptTask("C", 0), QueueOrder.next(listOf(QueuedRecording("D", 0), c), null, counts::get) { _, _ -> true })
        assertNull(QueueOrder.next(listOf(a), null, counts::get) { _, _ -> false })
        assertNull(QueueOrder.next(emptyList(), null, counts::get) { _, _ -> true })
    }
}
