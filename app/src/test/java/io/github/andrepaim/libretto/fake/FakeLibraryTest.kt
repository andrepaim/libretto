package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.StartAt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The made-up shelf: adding, removing, downloads that can be paused and deleted, the total on the phone, one recording open. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeLibraryTest {
    private val frankenstein = FakeCatalog.WORKS.first { it.id == "w-frankenstein" }
    private val readerD = frankenstein.recordings[0]
    private val severalReaders = frankenstein.recordings[2]

    private fun TestScope.library(seeded: Boolean = false) = FakeLibrary(backgroundScope, seeded = seeded, stepMs = 100, clock = { testScheduler.currentTime })

    private fun TestScope.settle(ms: Long = 60_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun addingPutsARecordingOnTheShelfWithNothingDownloaded() = runTest {
        val lib = library()
        lib.add(readerD, frankenstein.summary)
        val entry = lib.shelf.value.single()
        assertEquals(readerD.id, entry.recording.id)
        assertEquals(AudioOnPhone.Streams, entry.audio)
        assertEquals(0L, entry.bytesOnPhone)
        assertFalse(entry.started)
        lib.add(readerD, frankenstein.summary)
        assertEquals("added once", 1, lib.shelf.value.size)
        lib.remove(readerD.id)
        assertTrue(lib.shelf.value.isEmpty())
    }

    @Test fun aDownloadGoesPartByPartAndCanBePausedContinuedAndDeleted() = runTest {
        val lib = library()
        val before = lib.storage.value.totalBytes
        lib.download(readerD.id)
        assertEquals("downloading adds it to the shelf", readerD.id, lib.shelf.value.single().recording.id)
        settle(250)
        val going = lib.shelf.value.single().audio as AudioOnPhone.Downloading
        assertEquals(2, going.partsDone)
        lib.pauseDownload(readerD.id)
        val paused = lib.shelf.value.single()
        assertEquals(AudioOnPhone.Paused::class, paused.audio::class)
        assertEquals(2, (paused.audio as AudioOnPhone.Paused).partsDone)
        assertTrue(paused.bytesOnPhone > 0)
        assertEquals(before + paused.bytesOnPhone, lib.storage.value.totalBytes)
        lib.download(readerD.id)
        settle()
        val done = lib.shelf.value.single()
        assertEquals(AudioOnPhone.Downloaded, done.audio)
        assertEquals(readerD.sizeBytes, done.bytesOnPhone)
        lib.deleteAudio(readerD.id)
        assertEquals(AudioOnPhone.Streams, lib.shelf.value.single().audio)
        assertEquals(before, lib.storage.value.totalBytes)
    }

    @Test fun aFailedDownloadKeepsThePartsDoneAndSaysWhetherTryingAgainHelps() = runTest {
        val lib = library()
        lib.script.failAfterParts = 1
        lib.script.problem = AudioProblem.NO_SPACE
        lib.download(readerD.id)
        settle()
        val failed = lib.shelf.value.single().audio as AudioOnPhone.Failed
        assertEquals(AudioProblem.NO_SPACE, failed.problem)
        assertTrue(failed.retryable)
        assertEquals(1, failed.partsDone)
    }

    @Test fun openingARecordingMakesItTheOneInThePlayerAtItsPlaceOrAtThePartChosen() = runTest {
        val lib = library()
        lib.open(readerD, frankenstein.summary)
        assertEquals(readerD.id, lib.opened.value)
        assertEquals(ListeningPlace(1, "Letter 1", 0), lib.shelf.value.single().listening)
        lib.open(severalReaders, frankenstein.summary, StartAt.Part(2))
        assertEquals(severalReaders.id, lib.opened.value)
        assertEquals("most recently opened first", severalReaders.id, lib.shelf.value.first().recording.id)
        assertEquals(ListeningPlace(2, "Letter 2", 0), lib.shelf.value.first().listening)
        // Back to Reader D: its own place is kept.
        lib.open(readerD, frankenstein.summary)
        assertEquals(ListeningPlace(1, "Letter 1", 0), lib.shelf.value.first().listening)
        lib.remove(readerD.id)
        assertNull(lib.opened.value)
    }

    @Test fun theStandInPlaysTheOpenedRecordingAndMovesItsPlace() = runTest {
        val lib = library()
        lib.open(readerD, frankenstein.summary)
        val player = lib.standIn
        player.togglePlay()
        settle(5_000)
        val state = player.state.value!!
        assertTrue(state.isPlaying)
        assertTrue(state.ms in 4_000L..6_000L)
        val entry = lib.shelf.value.single()
        assertEquals(state.ms, entry.listening!!.ms)
        assertEquals(state.ms, entry.bookPositionMs)
        player.seekBy(-15_000)
        assertEquals(0L, player.state.value!!.ms)
        player.pause()
        assertFalse(player.state.value!!.isPlaying)
    }

    @Test fun theSeededShelfHasEveryStateMyBooksShows() = runTest {
        val shelf = library(seeded = true).shelf.value
        assertTrue(shelf.any { it.audio == AudioOnPhone.Downloaded && it.inProgress })
        assertTrue(shelf.any { it.audio is AudioOnPhone.Paused })
        assertTrue(shelf.any { it.audio == AudioOnPhone.Streams && !it.started })
        assertTrue(shelf.any { it.finished })
        assertTrue(shelf.any { it.reading != null && it.listening != null })
        assertTrue(shelf.any { it.recording.offers.audioOnly && it.inProgress })
        assertTrue(shelf.any { it.audio is AudioOnPhone.Failed })
    }
}
