package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.fake.FakePartRecogniser
import io.github.andrepaim.libretto.fake.FakeModelGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.transcript.FailReason
import libretto.core.transcript.TranscriptJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The queue of transcripts over fakes: the order of the parts and the recordings, what a jump or
 * an arrival does to the part being recognised, a killed app, cancelling and removing, failures
 * and waits. Every recording is four seconds a part, recognised in windows of a second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rigTest(block: suspend TestScope.(QueueRig) -> Unit) = runTest {
        val rig = QueueRig(tmp.root, this)
        try {
            block(rig)
        } finally {
            rig.stopAll()
        }
    }

    private fun FakePartRecogniser.asked() = requests.map { "${it.recording}:${it.part}@${it.startMs}" }

    /** Holds recognition the first time it reaches [at] of [part] of [recording], until [release]. */
    private class Hold(val recording: String, val part: Int, val at: Long) {
        val release = CompletableDeferred<Unit>()
        private val reached = AtomicBoolean(false)
        val held: Boolean get() = reached.get()
        suspend fun gate(r: RecognitionRequest, ms: Long) {
            if (r.recording == recording && r.part == part && ms == at && !reached.getAndSet(true)) release.await()
        }
    }

    private fun QueueRig.Process.transcript(id: String, part: Int) =
        File(store.root, "$id/${TranscriptStore.name(part)}").takeIf { it.isFile }?.let { (TranscriptJson.decode(it.readText()) as TranscriptJson.Decoded.Ok).transcript }

    // --- order -----------------------------------------------------------------------------

    @Test fun thePartListenedToFirstThenTheOnesAfterThenTheEarlierOnes() = rigTest { rig ->
        rig.recording("90001", 5)
        val p = rig.start()
        p.queue.make("90001", focus = 2)
        advanceUntilIdle()
        assertEquals(listOf("90001:2@0", "90001:3@0", "90001:4@0", "90001:0@0", "90001:1@0"), p.recogniser.asked())
        val status = p.queue.status("90001")
        p.scope.launch { status.collect {} }
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        for (i in 0 until 5) assertTrue(p.transcript("90001", i)!!.complete)
    }

    @Test fun withoutAFocusTheListenedPartOrTheStoredPlaceOrTheFirst() = rigTest { rig ->
        rig.recording("90001", 4)
        rig.recording("90002", 3)
        rig.recording("90003", 2)
        rig.audio.places["90002"] = 1
        val p = rig.start()
        p.recogniser.gate = { _, _ -> CompletableDeferred<Unit>().await() } // nothing finishes: only the first request of each is seen
        p.queue.listening("90001", 3)
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90001:3@0"), p.recogniser.asked())
        p.queue.cancel("90001")
        p.queue.make("90002")
        advanceUntilIdle()
        assertEquals("90002:1@0", p.recogniser.asked().last())
        p.queue.cancel("90002")
        p.queue.make("90003")
        advanceUntilIdle()
        assertEquals("90003:0@0", p.recogniser.asked().last())
    }

    @Test fun aJumpStopsTheRunningPartWhichGoesOnLaterFromItsLastWindow() = rigTest { rig ->
        rig.recording("90001", 4)
        val hold = Hold("90001", 1, 2_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        p.queue.listening("90001", 1)
        p.queue.make("90001")
        advanceUntilIdle()
        assertTrue(hold.held)
        assertEquals(2_000, p.transcript("90001", 1)!!.throughMs)
        // The listener jumps to part 4: part 2 stops at once, keeping its two windows.
        p.queue.listening("90001", 3)
        advanceUntilIdle()
        assertEquals(listOf("90001:1@0", "90001:3@0", "90001:0@0", "90001:1@2000", "90001:2@0"), p.recogniser.asked())
        val one = p.transcript("90001", 1)!!
        assertTrue(one.complete)
        assertEquals(FakePartRecogniser.invented("1.mp3", 4_000), one.phrases)
        assertEquals(1, p.recogniser.mostAtOnce)
    }

    @Test fun playingOnIntoThePartBeingRecognisedChangesNothing() = rigTest { rig ->
        rig.recording("90001", 3)
        val hold = Hold("90001", 1, 1_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        p.queue.make("90001", focus = 0)
        advanceUntilIdle()
        assertTrue(hold.held)
        p.queue.listening("90001", 1)
        advanceUntilIdle()
        hold.release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0", "90001:2@0"), p.recogniser.asked())
    }

    @Test fun partsNotOnThePhoneWaitAndJoinWhenTheyArrive() = rigTest { rig ->
        rig.recording("90001", 3, onPhone = setOf(0, 1))
        val p = rig.start()
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0"), p.recogniser.asked())
        assertEquals(listOf(PartState.Done, PartState.Done, PartState.Queued(Wait.DOWNLOAD, 0)), status.value.parts)
        assertEquals(WholeState.Queued(Wait.DOWNLOAD), status.value.whole)
        rig.audio.set("90001", 2, rig.file("90001", 2))
        advanceUntilIdle()
        assertEquals("90001:2@0", p.recogniser.asked().last())
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun aPartThatComesFirstArrivingStopsTheRunningOne() = rigTest { rig ->
        rig.recording("90001", 3, onPhone = setOf(0))
        val hold = Hold("90001", 0, 1_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        p.queue.make("90001", focus = 2)
        advanceUntilIdle()
        assertTrue(hold.held)
        rig.audio.set("90001", 2, rig.file("90001", 2))
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:2@0", "90001:0@1000"), p.recogniser.asked())
    }

    @Test fun oneRecognitionAtATimeAndRecordingsInTheOrderAskedFor() = rigTest { rig ->
        rig.recording("90001", 2)
        rig.recording("90002", 2)
        val p = rig.start()
        p.queue.make("90002")
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90002:0@0", "90002:1@0", "90001:0@0", "90001:1@0"), p.recogniser.asked())
        assertEquals(1, p.recogniser.mostAtOnce)
    }

    @Test fun theRecordingListenedToComesFirst() = rigTest { rig ->
        rig.recording("90001", 2)
        rig.recording("90002", 2)
        val hold = Hold("90001", 0, 1_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        p.queue.make("90001")
        p.queue.make("90002")
        advanceUntilIdle()
        assertTrue(hold.held)
        // The person opens the second recording at its second part.
        p.queue.listening("90002", 1)
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90002:1@0", "90002:0@0", "90001:0@1000", "90001:1@0"), p.recogniser.asked())
    }

    // --- a killed app -----------------------------------------------------------------------------

    @Test fun aKilledAppPicksUpTheQueueAndTheHalfMadePart() = rigTest { rig ->
        rig.recording("90001", 3)
        rig.recording("90002", 1)
        val first = rig.start()
        // The first process gets two windows into the first part, then is killed: it never goes on.
        first.recogniser.gate = { r, at -> if (r.part == 0 && at == 2_000L) CompletableDeferred<Unit>().await() }
        first.queue.make("90001", focus = 0)
        first.queue.make("90002")
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0"), first.recogniser.asked())
        assertTrue(File(tmp.root, "transcripts/${TranscriptQueue.QUEUE_FILE}").isFile)
        assertEquals(2_000, first.transcript("90001", 0)!!.throughMs)

        // A new process over the same files, with nothing asked of it.
        val second = rig.start()
        advanceUntilIdle()
        assertEquals(listOf("90001:0@2000", "90001:1@0", "90001:2@0", "90002:0@0"), second.recogniser.asked())
        val part0 = second.transcript("90001", 0)!!
        assertTrue(part0.complete)
        assertEquals("the phrases of one uninterrupted run, each once", FakePartRecogniser.invented("0.mp3", 4_000), part0.phrases)
        val status = second.queue.status("90001")
        val watching = second.scope.launch { status.collect {} }
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun aKilledAppKeepsTheFocusAndTheFailures() = rigTest { rig ->
        rig.recording("90001", 4)
        val first = rig.start()
        // From part 2: part 2 is made, part 3 fails, part 4 is half made when the app is killed.
        first.recogniser.failAt = { r, _ -> if (r.part == 2) RecognitionFailure(RecognitionFailure.Kind.DAMAGED_AUDIO, "Part 3 cannot be decoded.") else null }
        first.recogniser.gate = { r, at -> if (r.part == 3 && at == 1_000L) CompletableDeferred<Unit>().await() }
        first.queue.make("90001", focus = 1)
        advanceUntilIdle()
        assertEquals(listOf("90001:1@0", "90001:2@0", "90001:3@0"), first.recogniser.asked())
        val second = rig.start()
        advanceUntilIdle()
        // Part 4 goes on before part 1: the focus is kept. Part 3 is not tried again by itself.
        assertEquals(listOf("90001:3@1000", "90001:0@0"), second.recogniser.asked())
        val status = second.queue.status("90001")
        val watching = second.scope.launch { status.collect {} }
        advanceUntilIdle()
        assertEquals(PartState.Failed(libretto.core.transcript.PartFailure(FailReason.DAMAGED_AUDIO, "Part 3 cannot be decoded."), 0), status.value.parts[2])
        assertEquals(WholeState.Failed(listOf(2)), status.value.whole)
        second.recogniser.failAt = { _, _ -> null }
        second.queue.retry("90001")
        advanceUntilIdle()
        assertEquals("90001:2@0", second.recogniser.asked().last())
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun aMadePartThatCannotBeReadOnceIsNotOverwritten() = rigTest { rig ->
        rig.recording("90001", 1)
        val first = rig.start()
        first.queue.make("90001")
        advanceUntilIdle()
        val file = first.store.file("90001", 0)
        assertTrue(first.transcript("90001", 0)!!.complete)
        val before = file.readBytes()
        // The next process cannot read the part's file when it starts (a passing storage error).
        file.setReadable(false)
        val second = try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            rig.start().also { p ->
                p.recogniser.gate = { _, _ -> CompletableDeferred<Unit>().await() }
                advanceUntilIdle()
            }
        } finally {
            file.setReadable(true)
        }
        assertTrue("its bytes are unchanged", before.contentEquals(file.readBytes()))
        assertEquals("the made part is not heard again", emptyList<String>(), second.recogniser.asked())
        // The storage is well again: "Try again" reads it, and it is made.
        second.queue.retry("90001")
        val status = second.queue.status("90001")
        val watching = second.scope.launch { status.collect {} }
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        assertEquals(emptyList<String>(), second.recogniser.asked())
        watching.cancel()
    }

    // Round 2, area C, finding 1: an I/O error reading the queue's file starts an empty queue, and
    // the next change saved writes that queue over the file that could not be read.
    @Test fun aQueueFileThatCannotBeReadOnceIsNotOverwritten() = rigTest { rig ->
        rig.recording("90001", 2)
        rig.recording("90002", 1)
        rig.recording("90003", 1)
        val first = rig.start()
        first.queue.make("90001", focus = 1)
        first.queue.make("90002")
        advanceUntilIdle()
        val file = File(tmp.root, "transcripts/${TranscriptQueue.QUEUE_FILE}")
        assertTrue(file.isFile)
        // The next process cannot read the queue's file when it starts (a passing storage error).
        file.setReadable(false)
        val second = try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            rig.start().also { advanceUntilIdle() }
        } finally {
            file.setReadable(true)
        }
        // The storage is well again; the person asks for one more transcript.
        second.queue.make("90003")
        advanceUntilIdle()
        val kept = (libretto.core.transcript.TranscriptQueueJson.decode(file.readText()) as libretto.core.transcript.TranscriptQueueJson.Decoded.Ok).recordings
        assertEquals("the recordings queued before are kept: $kept", listOf("90001", "90002", "90003"), kept.map { it.id })
        assertEquals(1, kept.first().focus)
    }

    @Test fun aRecordingCancelledWhileTheQueueFileCouldNotBeReadStaysCancelled() = rigTest { rig ->
        rig.recording("90001", 1)
        rig.recording("90002", 1)
        rig.recording("90003", 1)
        val first = rig.start()
        first.queue.make("90001")
        first.queue.make("90002")
        advanceUntilIdle()
        val file = File(tmp.root, "transcripts/${TranscriptQueue.QUEUE_FILE}")
        file.setReadable(false)
        val second = try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            rig.start().also { p ->
                advanceUntilIdle()
                // Cancelled while the file still cannot be read: nothing is written, and it is remembered.
                p.queue.cancel("90002")
                advanceUntilIdle()
            }
        } finally {
            file.setReadable(true)
        }
        second.queue.make("90003")
        advanceUntilIdle()
        val kept = (libretto.core.transcript.TranscriptQueueJson.decode(file.readText()) as libretto.core.transcript.TranscriptQueueJson.Decoded.Ok).recordings
        assertEquals(listOf("90001", "90003"), kept.map { it.id })
        assertEquals(listOf("90001", "90003"), second.queue.queued.value)
    }

    // Issue #92: a part whose made transcript cannot be read is passed over; the screens showed it
    // as queued and "waiting for its turn", with Cancel as the only action.
    @Test fun aPartThatCannotBeReadIsShownWithTryAgain() = rigTest { rig ->
        rig.recording("90001", 1)
        val first = rig.start()
        first.queue.make("90001")
        advanceUntilIdle()
        val file = first.store.file("90001", 0)
        file.setReadable(false)
        try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            val second = rig.start()
            second.recogniser.gate = { _, _ -> CompletableDeferred<Unit>().await() }
            val status = second.queue.status("90001")
            val watching = second.scope.launch { status.collect {} }
            advanceUntilIdle()
            assertEquals(emptyList<String>(), second.recogniser.asked())
            fun shown() = io.github.andrepaim.libretto.ui.transcript.TranscriptStatus.of(
                status.value, ModelDownload.None, io.github.andrepaim.libretto.speech.SpeechModel.TINY,
            )!!
            assertEquals(listOf(PartState.Queued(Wait.UNREADABLE, 0)), status.value.parts)
            assertEquals(io.github.andrepaim.libretto.ui.transcript.StatusLine.Unreadable, shown().line)
            assertEquals(
                listOf(io.github.andrepaim.libretto.ui.transcript.TranscriptAction.TRY_AGAIN, io.github.andrepaim.libretto.ui.transcript.TranscriptAction.CANCEL),
                shown().actions,
            )
            // Still unreadable: Try again keeps it so.
            second.queue.retry("90001")
            advanceUntilIdle()
            assertEquals(io.github.andrepaim.libretto.ui.transcript.StatusLine.Unreadable, shown().line)
            // The storage is well again, the screen still open: its Try again reads the part, nothing is heard again.
            file.setReadable(true)
            second.queue.retry("90001")
            advanceUntilIdle()
            assertEquals(WholeState.Done, status.value.whole)
            assertEquals(io.github.andrepaim.libretto.ui.transcript.StatusLine.Made, shown().line)
            assertEquals(emptyList<String>(), second.recogniser.asked())
            watching.cancel()
        } finally {
            file.setReadable(true)
        }
    }

    // Issue #80, left open: the queue learns which parts are made by reading their files whole. Not
    // reading them at start needs a small per-recording summary file (a change to formats.md
    // section 17) or a reader of a file's head that relies on the order of its keys.
    @Ignore("issue #80, open: every queued recording's whole transcript is read into memory at start")
    @Test fun aRestartDoesNotReadTheTranscriptsOfMadeRecordingsNobodyLooksAt() = rigTest { rig ->
        rig.recording("90001", 3)
        val first = rig.start()
        first.queue.make("90001")
        advanceUntilIdle()
        assertTrue((0 until 3).all { first.transcript("90001", it)!!.complete })
        // A new process: the recording is made and stays queued; no screen asks for its text.
        val second = rig.start()
        advanceUntilIdle()
        assertEquals(listOf("90001"), second.queue.queued.value)
        assertEquals(emptyList<String>(), second.recogniser.asked())
        assertNull("no phrase of it is held in memory", second.store.cached("90001"))
    }

    // --- cancel, remove ------------------------------------------------------------------------------

    @Test fun cancelKeepsWhatIsMadeAndMakeGoesOnFromIt() = rigTest { rig ->
        rig.recording("90001", 2)
        rig.recording("90002", 1)
        val hold = Hold("90001", 0, 2_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        p.queue.make("90002")
        advanceUntilIdle()
        assertEquals(PartState.Running(50), status.value.parts[0])
        assertEquals(WholeState.Running(0, 25), status.value.whole)
        p.queue.cancel("90001")
        advanceUntilIdle()
        // The next recording goes on; the first keeps its half part.
        assertEquals(listOf("90001:0@0", "90002:0@0"), p.recogniser.asked())
        assertEquals(listOf(PartState.Partly(50), PartState.None()), status.value.parts)
        assertEquals(WholeState.Partly(25), status.value.whole)
        assertEquals(listOf("90002"), p.queue.queued.value)
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90002:0@0", "90001:0@2000", "90001:1@0"), p.recogniser.asked())
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun removeDeletesTheTranscriptEvenWhileItIsBeingMade() = rigTest { rig ->
        rig.recording("90001", 2)
        val hold = Hold("90001", 1, 1_000)
        val p = rig.start()
        p.recogniser.gate = hold::gate
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertTrue(hold.held)
        p.queue.remove("90001")
        advanceUntilIdle()
        assertFalse(File(p.store.root, "90001").exists())
        assertEquals(listOf(PartState.None(), PartState.None()), status.value.parts)
        assertEquals(WholeState.None, status.value.whole)
        assertNull(p.transcript("90001", 0))
        watching.cancel()
    }

    // --- failures and waits --------------------------------------------------------------------------

    @Test fun aDamagedPartFailsAndTheOthersGoOn() = rigTest { rig ->
        rig.recording("90001", 3)
        val p = rig.start()
        p.recogniser.failAt = { r, at -> if (r.part == 1 && at == 2_000L) RecognitionFailure(RecognitionFailure.Kind.RECOGNISER, "The recogniser stopped.") else null }
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0", "90001:2@0"), p.recogniser.asked())
        // The failed part keeps what it made before it failed.
        assertEquals(PartState.Failed(libretto.core.transcript.PartFailure(FailReason.RECOGNISER, "The recogniser stopped."), 50), status.value.parts[1])
        p.recogniser.failAt = { _, _ -> null }
        p.queue.make("90001") // asking again tries it again
        advanceUntilIdle()
        assertEquals("90001:1@2000", p.recogniser.asked().last())
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun aPartWhoseAudioWentAwayWaitsForItInsteadOfFailing() = rigTest { rig ->
        rig.recording("90001", 2)
        val p = rig.start()
        p.recogniser.failAt = { r, at ->
            if (r.part == 0 && at == 1_000L) {
                r.audio.delete() // the person deleted the audio while it was being recognised
                RecognitionFailure(RecognitionFailure.Kind.DAMAGED_AUDIO, "The file cannot be read.")
            } else null
        }
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        rig.audio.set("90001", 0, null)
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0"), p.recogniser.asked())
        assertEquals(listOf(PartState.Queued(Wait.DOWNLOAD, 25), PartState.Done), status.value.parts)
        p.recogniser.failAt = { _, _ -> null }
        rig.audio.set("90001", 0, rig.file("90001", 0))
        advanceUntilIdle()
        assertEquals("90001:0@1000", p.recogniser.asked().last())
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun withoutAModelTheQueueWaitsForOne() = rigTest { rig ->
        rig.recording("90001", 2)
        rig.models.model = null
        val p = rig.start()
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), p.recogniser.asked())
        assertEquals(listOf(PartState.Queued(Wait.MODEL, 0), PartState.Queued(Wait.MODEL, 0)), status.value.parts)
        assertEquals(WholeState.Queued(Wait.MODEL), status.value.whole)
        rig.models.model = FakeModelGate.READY
        p.queue.wake()
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0"), p.recogniser.asked())
        watching.cancel()
    }

    @Test fun aModelLostWhileRecognisingStopsTheQueueAtItsLastWindow() = rigTest { rig ->
        rig.recording("90001", 2)
        val p = rig.start()
        p.recogniser.failAt = { r, at -> if (r.part == 0 && at == 3_000L && r.startMs == 0L) RecognitionFailure(RecognitionFailure.Kind.NO_MODEL, "The model cannot be loaded.") else null }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0"), p.recogniser.asked())
        assertEquals(3_000, p.transcript("90001", 0)!!.throughMs)
        p.queue.wake()
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:0@3000", "90001:1@0"), p.recogniser.asked())
    }

    @Test fun withNoRoomTheQueueWaitsAndTryAgainGoesOn() = rigTest { rig ->
        rig.recording("90001", 1)
        val blocked = File(tmp.root, "full")
        blocked.writeText("a file where the folder should be")
        val p = rig.start(storeRoot = blocked)
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(WholeState.Queued(Wait.STORAGE), status.value.whole)
        assertTrue(rig.reports.any { "could not be kept" in it })
        blocked.delete()
        p.queue.retry("90001")
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        watching.cancel()
    }

    @Test fun aTranscriptOfOtherAudioIsMadeAgain() = rigTest { rig ->
        rig.recording("90001", 2)
        val p = rig.start()
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        // Part 1 is downloaded again and its bytes are not the same: its transcript no longer fits it.
        val other = rig.file("90001", 0, variant = 1)
        rig.audio.set("90001", 0, other)
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0", "90001:1@0", "90001:0@0"), p.recogniser.asked())
        assertEquals(other.identity, p.transcript("90001", 0)!!.audio)
        assertEquals(WholeState.Done, status.value.whole)
        // Not asked for any more, another change of the audio leaves the part without a usable transcript.
        p.queue.cancel("90001")
        rig.audio.set("90001", 1, rig.file("90001", 1, variant = 2))
        advanceUntilIdle()
        assertEquals(PartState.None(otherAudio = true), status.value.parts[1])
        val transcript = p.queue.transcript("90001")
        p.scope.launch { transcript.collect {} }
        advanceUntilIdle()
        assertNull(transcript.value!!.part(1))
        assertEquals(other.identity, transcript.value!!.part(0)!!.audio)
        watching.cancel()
    }

    // --- with a runner (the service) -----------------------------------------------------------------

    @Test fun withARunnerTheQueueAsksItToRun() = rigTest { rig ->
        rig.recording("90001", 1)
        rig.recording("90002", 1)
        var wakes = 0
        val p = rig.start(runner = { wakes++ })
        p.queue.make("90001")
        advanceUntilIdle()
        assertTrue(wakes >= 1)
        assertEquals(emptyList<String>(), p.recogniser.asked())
        p.queue.runAll()
        assertEquals(listOf("90001:0@0"), p.recogniser.asked())
        val before = wakes
        p.queue.make("90002")
        advanceUntilIdle()
        assertTrue(wakes > before)
        p.queue.runAll()
        assertEquals(listOf("90001:0@0", "90002:0@0"), p.recogniser.asked())
    }

    @Test fun aStatusWatchedBeforeTheRecordingWasOnTheShelfFollowsItOnceItIsQueued() = rigTest { rig ->
        // The book page shows a recording before it is added; the download adds it, then Make transcript.
        val p = rig.start(runner = { })
        val status = p.queue.status("90001")
        val transcript = p.queue.transcript("90001")
        val watching = launch { status.collect {} }
        val reading = launch { transcript.collect {} }
        advanceUntilIdle()
        assertEquals(WholeState.None, status.value.whole)
        rig.recording("90001", 2, onPhone = emptySet())
        p.queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf(PartState.Queued(Wait.DOWNLOAD, 0), PartState.Queued(Wait.DOWNLOAD, 0)), status.value.parts)
        assertEquals(WholeState.Queued(Wait.DOWNLOAD), status.value.whole)
        // Its audio arrives and is recognised: the transcript is there for the page too.
        rig.audio.set("90001", 0, rig.file("90001", 0))
        advanceUntilIdle()
        p.queue.runAll()
        advanceUntilIdle()
        assertEquals(PartState.Done, status.value.parts[0])
        assertEquals(true, transcript.value?.part(0)?.complete)
        watching.cancel()
        reading.cancel()
    }

    @Test fun aRunCancelledPartWayIsAskedForAgainAtTheNextChange() = rigTest { rig ->
        // The service stopped at Android's time limit: its run is cancelled in the middle of a part.
        rig.recording("90001", 2)
        var wakes = 0
        val p = rig.start(runner = { wakes++ })
        val hold = Hold("90001", 0, 2_000)
        p.recogniser.gate = hold::gate
        p.queue.make("90001")
        advanceUntilIdle()
        val run = launch { p.queue.runAll() }
        advanceUntilIdle()
        assertTrue(hold.held)
        run.cancel()
        advanceUntilIdle()
        // When the person comes back, a change (here: wake) asks the runner for another run, which goes on.
        val before = wakes
        p.queue.wake()
        advanceUntilIdle()
        assertTrue("woken again after a cancelled run", wakes > before)
        hold.release.complete(Unit)
        p.queue.runAll()
        assertEquals(listOf("90001:0@0", "90001:0@2000", "90001:1@0"), p.recogniser.asked())
    }

    @Test fun theLanguageAndModelAreAskedForAndKept() = rigTest { rig ->
        rig.recording("90001", 1, language = "Portuguese")
        rig.recording("90002", 1, language = "Multilingual")
        val p = rig.start()
        p.queue.make("90001")
        p.queue.make("90002")
        advanceUntilIdle()
        assertEquals(listOf("pt", null), p.recogniser.requests.map { it.language })
        assertEquals("pt", p.transcript("90001", 0)!!.language)
        assertNull(p.transcript("90002", 0)!!.language)
        assertEquals(FakeModelGate.READY.model, p.transcript("90001", 0)!!.model)
    }

    @Test fun anotherModelStartsAHalfMadePartAgain() = rigTest { rig ->
        rig.recording("90001", 1)
        val first = rig.start()
        first.recogniser.gate = { _, at -> if (at == 2_000L) CompletableDeferred<Unit>().await() }
        first.queue.make("90001")
        advanceUntilIdle()
        rig.models.model = ReadyModel(libretto.core.transcript.SpeechModel("tiny", null), File("models/tiny.bin"))
        val second = rig.start()
        advanceUntilIdle()
        assertEquals(listOf("90001:0@0"), second.recogniser.asked())
        assertEquals("tiny", second.transcript("90001", 0)!!.model.name)
    }

    // --- the status's details -----------------------------------------------------------------

    @Test fun theEstimateComesFromThePaceMeasuredBetweenWindowsInThisRun() = rigTest { rig ->
        rig.recording("90001", 2)
        val hold = CompletableDeferred<Unit>()
        // Ten-minute parts in windows of a minute, each taking half a minute of work; held at the fifth.
        val recogniser = FakePartRecogniser(lengthOf = { 600_000 }, windowMs = 60_000)
        recogniser.gate = { _, at -> if (at == 240_000L) hold.await() else kotlinx.coroutines.delay(30_000) }
        val p = rig.start(recogniser, clock = { testScheduler.currentTime })
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.listening("90001", 0)
        p.queue.make("90001")
        advanceUntilIdle()
        // Three minutes of audio measured in a minute and a half (the first window, with the model's loading, is left out);
        // six minutes of the part are left, so three minutes of work.
        assertEquals(180_000L, status.value.estimateMs)
        assertEquals(0, status.value.listening)
        hold.complete(Unit)
        advanceUntilIdle()
        assertEquals(WholeState.Done, status.value.whole)
        assertNull(status.value.estimateMs)
        watching.cancel()
    }

    @Test fun beforeASecondWindowThereIsNoEstimate() = rigTest { rig ->
        rig.recording("90001", 1)
        val recogniser = FakePartRecogniser(lengthOf = { 600_000 }, windowMs = 60_000)
        recogniser.gate = { _, at -> if (at == 60_000L) CompletableDeferred<Unit>().await() else kotlinx.coroutines.delay(30_000) }
        val p = rig.start(recogniser, clock = { testScheduler.currentTime })
        val status = p.queue.status("90001")
        val watching = p.scope.launch { status.collect {} }
        p.queue.make("90001")
        advanceUntilIdle()
        assertTrue(status.value.whole is WholeState.Running)
        assertNull(status.value.estimateMs)
        watching.cancel()
    }
}
