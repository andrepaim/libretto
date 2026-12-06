package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.fake.FakeModelGate
import io.github.andrepaim.libretto.fake.FakePartRecogniser
import io.github.andrepaim.libretto.fake.FakeTranscriptAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import libretto.core.transcript.QueuedRecording
import libretto.core.transcript.TranscriptQueueJson
import org.junit.Assert.assertEquals
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CyclicBarrier

/**
 * The queue's file against its state when two threads change the queue at once: the queue's
 * state is changed under its lock, but each change hands its snapshot to the writer after the
 * lock is let go, so an older snapshot can be handed over (and written) after a newer one.
 */
class QueueSaveOrderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Ignore("issue pending: two queue changes at once can leave the older one in the file (a stress test: about a minute, and finds the fault about once in 3,000 rounds)")
    @Test fun theFileEndsAsTheQueueEndsWhenTwoThreadsChangeItAtOnce() {
        val file = File(tmp.root, "transcripts/queue.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = TranscriptStore(File(tmp.root, "transcripts"), Dispatchers.IO)
        val queue = TranscriptQueue(file, store, FakeTranscriptAudio(), FakePartRecogniser({ 0 }), FakeModelGate(null), scope, Dispatchers.IO)
        queue.make("90001", 0)
        queue.make("90002", 0)
        while (queue.queued.value.size < 2) Thread.sleep(1)
        var mismatches = 0
        var first: String? = null
        val rounds = 3_000
        repeat(rounds) { round ->
            val barrier = CyclicBarrier(2)
            val a = Thread { barrier.await(); queue.listening("90001", round * 2 + 1) }
            val b = Thread { barrier.await(); queue.listening("90002", round * 2 + 2) }
            a.start(); b.start(); a.join(); b.join()
            // Let the writer finish.
            var last: List<QueuedRecording>? = null
            for (i in 0 until 200) {
                Thread.sleep(1)
                if (!file.isFile) continue
                val now = (TranscriptQueueJson.decode(file.readText()) as? TranscriptQueueJson.Decoded.Ok)?.recordings
                if (now == last && i > 5) break
                last = now
            }
            val want = listOf(QueuedRecording("90001", round * 2 + 1), QueuedRecording("90002", round * 2 + 2))
            if (last != want) {
                // Not a write still under way: the file stays as it is.
                Thread.sleep(500)
                val settled = (TranscriptQueueJson.decode(file.readText()) as? TranscriptQueueJson.Decoded.Ok)?.recordings
                if (settled != want) {
                    mismatches++
                    if (first == null) first = "round $round: the file has $settled, the queue $want"
                }
            }
        }
        scope.cancel()
        assertEquals("rounds of $rounds whose file is not the queue (first: $first)", 0, mismatches)
    }
}
