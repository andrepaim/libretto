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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CyclicBarrier

/**
 * The queue's file against the queue (issue #74). Each change that is kept gets a revision under
 * the queue's lock, in the order of the changes, and the writer never writes a revision older than
 * the one in the file: the file always ends with the newest queue, whatever order the writers run
 * in. The tests wait for the writer by its revision, never by time.
 */
class QueueSaveOrderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "transcripts/queue.json") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() = scope.cancel()

    private fun queue() = TranscriptQueue(
        file, TranscriptStore(File(tmp.root, "transcripts"), Dispatchers.IO), FakeTranscriptAudio(),
        FakePartRecogniser({ 0 }), FakeModelGate(null), scope, Dispatchers.IO,
    )

    private fun inFile(): List<QueuedRecording>? = (TranscriptQueueJson.decode(file.readText()) as? TranscriptQueueJson.Decoded.Ok)?.recordings

    /** Waits until everything handed to the writer is in the file. */
    private fun TranscriptQueue.awaitSaved() {
        val until = System.nanoTime() + 60_000_000_000L
        while (savedRevision.value < handedRevision()) {
            check(System.nanoTime() < until) { "the writer did not reach revision ${handedRevision()} in a minute (at ${savedRevision.value})" }
            Thread.sleep(1)
        }
    }

    /** Two recordings queued, in this order. */
    private fun TranscriptQueue.withTwo(): TranscriptQueue {
        make("90001", 0)
        while (queued.value.isEmpty()) Thread.sleep(1)
        make("90002", 0)
        while (queued.value.size < 2) Thread.sleep(1)
        awaitSaved()
        return this
    }

    @Test fun anOlderQueueIsNeverWrittenAfterANewerOne() {
        val q = queue()
        val older = listOf(QueuedRecording("90001", 1))
        val newer = listOf(QueuedRecording("90001", 2))
        // As if two writers ran in the wrong order: the newer revision first, then the older.
        q.write(file, TranscriptQueue.Snapshot(2, newer))
        q.write(file, TranscriptQueue.Snapshot(1, older))
        assertEquals(newer, inFile())
        assertEquals(2L, q.savedRevision.value)
        // The same revision again is not written again.
        q.write(file, TranscriptQueue.Snapshot(2, older))
        assertEquals(newer, inFile())
    }

    @Test fun eachKeptChangeHasTheNextRevisionAndTheLastIsInTheFile() {
        val q = queue().withTwo()
        val before = q.handedRevision()
        q.listening("90001", 3)
        q.listening("90001", 3) // no change to the queue: nothing handed over
        q.listening("90002", 4)
        assertEquals(before + 2, q.handedRevision())
        q.awaitSaved()
        assertEquals(listOf(QueuedRecording("90001", 3), QueuedRecording("90002", 4)), inFile())
    }

    @Test fun theFileEndsAsTheQueueEndsWhenTwoThreadsChangeItAtOnce() {
        val q = queue().withTwo()
        val rounds = ROUNDS
        var first: String? = null
        var mismatches = 0
        repeat(rounds) { round ->
            val barrier = CyclicBarrier(2)
            val a = Thread { barrier.await(); q.listening("90001", round * 2 + 1) }
            val b = Thread { barrier.await(); q.listening("90002", round * 2 + 2) }
            a.start(); b.start(); a.join(); b.join()
            q.awaitSaved()
            val want = listOf(QueuedRecording("90001", round * 2 + 1), QueuedRecording("90002", round * 2 + 2))
            val got = inFile()
            if (got != want) {
                mismatches++
                if (first == null) first = "round $round: the file has $got, the queue $want"
            }
        }
        assertEquals("rounds of $rounds whose file is not the queue (first: $first)", 0, mismatches)
        assertTrue(q.savedRevision.value >= 2L * rounds)
    }

    private companion object {
        /** Kept short in the suite; the fix was checked with many more (see the commit). */
        const val ROUNDS = 1_000
    }
}
