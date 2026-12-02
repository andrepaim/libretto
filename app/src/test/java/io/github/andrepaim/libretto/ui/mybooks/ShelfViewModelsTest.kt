package io.github.andrepaim.libretto.ui.mybooks

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.player.LibraryPlayerViewModel
import io.github.andrepaim.libretto.ui.shelves.ShelvesViewModel
import io.github.andrepaim.libretto.ui.work.RecordingAction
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** My books, Home's shelves and the player of a library recording, as their view models see them. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShelfViewModelsTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.setUp(seeded: Boolean = true): Pair<FakeCatalog, FakeLibrary> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return FakeCatalog(backgroundScope, searchDelayMs = 0) to FakeLibrary(backgroundScope, seeded = seeded, stepMs = 100, clock = { testScheduler.currentTime + 100 })
    }

    private fun TestScope.settle(ms: Long = 1) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun myBooksSortsTheShelfUnderItsThreeChips() = runTest {
        val (_, library) = setUp()
        val vm = MyBooksViewModel(library)
        settle()
        val progress = vm.state.value.rows
        assertTrue(progress.isNotEmpty() && progress.none { it.entry.finished })
        assertFalse("the added, not started, come last", progress.last().entry.started)
        vm.select(MyBooksTab.FINISHED)
        settle()
        assertTrue(vm.state.value.rows.all { it.entry.finished })
        assertEquals(1f, vm.state.value.rows.first().progress)
        vm.select(MyBooksTab.DOWNLOADED)
        settle()
        val downloaded = vm.state.value.rows
        assertEquals("largest first", downloaded.map { it.entry.bytesOnPhone }.sortedDescending(), downloaded.map { it.entry.bytesOnPhone })
        assertTrue(downloaded.all { it.entry.bytesOnPhone > 0 })
        assertEquals(FakeLibrary.BASE_BYTES + downloaded.sumOf { it.entry.bytesOnPhone }, vm.state.value.storage.totalBytes)
    }

    @Test fun deletingTheAudioInMyBooksGivesTheSpaceBack() = runTest {
        val (_, library) = setUp()
        val vm = MyBooksViewModel(library)
        vm.select(MyBooksTab.DOWNLOADED)
        settle()
        val biggest = vm.state.value.rows.first()
        assertTrue(RecordingAction.DELETE_AUDIO in biggest.actions)
        val before = vm.state.value.storage.totalBytes
        vm.act(biggest.entry.recording.id, RecordingAction.DELETE_AUDIO)
        settle()
        assertEquals(before - biggest.entry.bytesOnPhone, vm.state.value.storage.totalBytes)
        assertTrue(vm.state.value.rows.none { it.entry.recording.id == biggest.entry.recording.id })
        assertEquals(AudioOnPhone.Streams, library.shelf.value.first { it.recording.id == biggest.entry.recording.id }.audio)
    }

    @Test fun searchInMyBooksFiltersByTitleAuthorOrReader() = runTest {
        val (_, library) = setUp()
        val vm = MyBooksViewModel(library)
        vm.setFilter("shelley")
        settle()
        assertEquals(listOf("Frankenstein"), vm.state.value.rows.map { it.entry.work.title })
        vm.setFilter(null)
        settle()
        assertTrue(vm.state.value.rows.size > 1)
    }

    @Test fun anEmptyShelfSaysSo() = runTest {
        val (_, library) = setUp(seeded = false)
        val vm = MyBooksViewModel(library)
        settle()
        assertTrue(vm.state.value.shelfEmpty)
    }

    @Test fun homeHasTheShelvesAndTheMadeUpRecordingOpenInThePlayer() = runTest {
        val (catalog, library) = setUp()
        val vm = ShelvesViewModel(catalog, library)
        settle()
        assertEquals(ShelfKind.entries, vm.state.value.shelves.map { it.kind })
        assertNull(vm.state.value.opened)
        val pride = library.shelf.value.first { it.work.title == "Pride and Prejudice" }
        library.open(pride.recording, pride.work)
        settle()
        assertEquals(pride.recording.id, vm.state.value.opened!!.entry.recording.id)
        vm.togglePlay()
        settle(2_000)
        assertTrue(vm.state.value.opened!!.isPlaying)
    }

    @Test fun theAudioOnlyPlayerHasNoReadAlongAndTheWholeBooksProgress() = runTest {
        val (catalog, library) = setUp()
        val vm = LibraryPlayerViewModel(catalog, library)
        settle()
        assertNull(vm.state.value)
        val pride = library.shelf.value.first { it.work.title == "Pride and Prejudice" }
        library.open(pride.recording, pride.work)
        settle()
        val s = vm.state.value!!
        assertFalse(s.readsAlong)
        assertEquals(listOf(Label.AUDIO_ONLY), s.offers!!.labels)
        assertTrue(s.streaming)
        assertEquals(3, s.partNumber)
        assertEquals(pride.bookPositionMs, s.bookPositionMs)
        assertEquals(pride.recording.durationMs, s.bookDurationMs)
        assertTrue("Pride and Prejudice has three recordings", s.canSwitch)
    }

    @Test fun switchingSaysWhatCarriesOverAndAsksWhereARecordingWithoutTimingsStarts() = runTest {
        val (catalog, library) = setUp()
        val vm = LibraryPlayerViewModel(catalog, library)
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        library.open(alice.recordings[0], alice.summary)
        settle()
        vm.openSwitch()
        settle()
        val options = vm.switch.value!!.options
        assertEquals(listOf(true, false, false), options.map { it.nowPlaying })
        assertEquals("Text available · Transcript · 2 h 41 min", options[1].line)
        assertEquals("Audio only · 2 h 19 min · several readers", options[2].line)
        assertEquals("Two readers’ times do not match, so you choose where it starts.", options[1].carries)
        vm.switchTo(options[1].recording.id)
        settle()
        val chooser = vm.switch.value!!.chooser
        assertNotNull(chooser)
        assertEquals(alice.recordings[0].id, library.opened.value)
        vm.choose(StartAt.Part(2))
        settle()
        assertNull(vm.switch.value)
        assertEquals(alice.recordings[1].id, library.opened.value)
        assertEquals(2, vm.state.value!!.partNumber)
        // And back: Reader A continues from its own place, kept while Reader B played.
        vm.openSwitch()
        settle()
        assertEquals("Will continue from Chapter 1: Down the Rabbit-Hole, 0:00", vm.switch.value!!.options[0].carries)
        assertEquals("Paused at Chapter 2: The Pool of Tears, 0:00 · kept if you come back", vm.switch.value!!.options[1].carries)
        vm.switchTo(alice.recordings[0].id)
        settle()
        assertEquals(alice.recordings[0].id, library.opened.value)
    }
}
