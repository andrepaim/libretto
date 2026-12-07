package io.github.andrepaim.libretto.ui.mybooks

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.player.SwitchRecordingViewModel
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

/** My books, Home's shelves and Switch recording, as their view models see them. */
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
        // The storage line counts the downloaded audio; the catalog is a line of its own.
        assertEquals(downloaded.sumOf { it.entry.bytesOnPhone }, vm.state.value.storage.totalBytes)
        assertEquals(FakeLibrary.BASE_BYTES, vm.state.value.storage.catalogBytes)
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

    @Test fun homeHasTheShelvesAndTheShelfsEntryOfTheRecordingOpenInThePlayer() = runTest {
        val (catalog, library) = setUp()
        val vm = ShelvesViewModel(catalog, library)
        settle()
        assertEquals(ShelfKind.entries, vm.state.value.shelves.map { it.kind })
        assertNull(vm.state.value.opened)
        val pride = library.shelf.value.first { it.work.title == "Pride and Prejudice" }
        library.open(pride.recording, pride.work)
        settle()
        assertEquals(pride.recording.id, vm.state.value.opened!!.recording.id)
        assertEquals("the Continue card opens its work", "w-pride", vm.state.value.opened!!.work.id)
    }

    @Test fun switchingSaysWhatCarriesOverAndAsksWhereARecordingWithoutTimingsStarts() = runTest {
        val (catalog, library) = setUp()
        val vm = SwitchRecordingViewModel(catalog, library)
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        library.open(alice.recordings[0], alice.summary)
        settle()
        assertTrue("Alice has three recordings", vm.canSwitch.value)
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
        assertEquals(2, library.shelf.value.first { it.recording.id == alice.recordings[1].id }.listening!!.part)
        // And back: Reader A continues from its own place, kept while Reader B played.
        vm.openSwitch()
        settle()
        assertEquals("Will continue from Chapter 2: The Pool of Tears, 0:41", vm.switch.value!!.options[0].carries)
        assertEquals("Paused at Chapter 2: The Pool of Tears, 0:00 · kept if you come back", vm.switch.value!!.options[1].carries)
        vm.switchTo(alice.recordings[0].id)
        settle()
        assertEquals(alice.recordings[0].id, library.opened.value)
    }

    @Test fun aWorkWithOneRecordingOffersNoSwitch() = runTest {
        val (catalog, library) = setUp()
        val vm = SwitchRecordingViewModel(catalog, library)
        val wallpaper = FakeCatalog.WORKS.first { it.id == "w-yellow-wallpaper" }
        library.open(wallpaper.recordings[0], wallpaper.summary)
        settle()
        assertFalse(vm.canSwitch.value)
    }

    /**
     * #31: audio on the phone of a recording that can no longer stream cannot be downloaded again;
     * the storage line does not promise it, and Delete audio's confirmation says so.
     */
    @Test fun audioThatCannotComeBackIsNotPromisedBack() = runTest {
        val (_, base) = setUp(seeded = false)
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        val listed = io.github.andrepaim.libretto.library.ShelfEntry(alice.recordings[0], alice.summary, AudioOnPhone.Downloaded, 41_000_000, null)
        val shelf = kotlinx.coroutines.flow.MutableStateFlow(listOf(listed))
        val library = object : io.github.andrepaim.libretto.library.Library by base {
            override val shelf = shelf
        }
        val vm = MyBooksViewModel(library)
        vm.select(MyBooksTab.DOWNLOADED)
        settle()
        assertFalse(vm.state.value.someCannotComeBack)
        shelf.value = listOf(listed.copy(listed = false, canStream = false))
        settle()
        assertTrue(vm.state.value.someCannotComeBack)
        assertEquals(io.github.andrepaim.libretto.R.string.delete_audio_body, io.github.andrepaim.libretto.ui.work.deleteAudioBody(canDownloadAgain = true))
        assertEquals(io.github.andrepaim.libretto.R.string.delete_audio_body_gone, io.github.andrepaim.libretto.ui.work.deleteAudioBody(canDownloadAgain = false))
    }

    // --- Review round 2, area F: faults found, ignored until their issues are fixed ------------------

    /**
     * Finding 12: the switcher looks the open recording's work up only when the open recording
     * changes. At a start with a recording already open, the catalog in use is not open yet
     * (PhoneCatalog answers nothing until it is); when it arrives, nothing looks again, and Switch
     * recording stays out of the menu.
     */
    @org.junit.Ignore("issue pending: Switch recording stays hidden when the catalog opens after the recording")
    @Test fun switchIsOfferedOnceTheCatalogArrivesAfterTheRecordingWasOpened() = runTest {
        val (base, library) = setUp()
        val inUse = kotlinx.coroutines.flow.MutableStateFlow(false)
        val catalogState = kotlinx.coroutines.flow.MutableStateFlow(base.state.value)
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by base {
            override val state = catalogState
            override suspend fun workOf(recordingId: String) = if (inUse.value) base.workOf(recordingId) else null
        }
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        library.open(alice.recordings[0], alice.summary)
        val vm = SwitchRecordingViewModel(catalog, library)
        settle()
        assertFalse("no catalog yet", vm.canSwitch.value)
        // The catalog is opened: another generation in use.
        inUse.value = true
        catalogState.value = catalogState.value.copy(generation = catalogState.value.generation + 1)
        settle()
        assertTrue("Alice has three recordings", vm.canSwitch.value)
    }

    /**
     * Finding 13: P32, "When the person picks a section, the audio place is the start of that file
     * and playback runs". The work page's chooser opens with play = true; the player's switch
     * chooser leaves it false, so the part chosen waits paused.
     */
    @org.junit.Ignore("issue pending: Choosing a part in the player's switch chooser does not start playback")
    @Test fun aPartChosenInTheSwitchChooserPlays() = runTest {
        val (catalog, base) = setUp()
        val opened = mutableListOf<Pair<io.github.andrepaim.libretto.library.StartAt, Boolean>>()
        val library = object : io.github.andrepaim.libretto.library.Library by base {
            override fun open(recording: io.github.andrepaim.libretto.library.RecordingSummary, work: io.github.andrepaim.libretto.library.WorkSummary, start: StartAt, play: Boolean) {
                opened += start to play
                base.open(recording, work, start, play)
            }
        }
        val vm = SwitchRecordingViewModel(catalog, library)
        val alice = FakeCatalog.WORKS.first { it.id == "w-alice" }
        library.open(alice.recordings[0], alice.summary)
        settle()
        vm.openSwitch()
        settle()
        vm.switchTo(vm.switch.value!!.options[1].recording.id)
        settle()
        assertNotNull(vm.switch.value!!.chooser)
        vm.choose(StartAt.Part(2))
        settle()
        assertEquals(StartAt.Part(2) to true, opened.last())
    }
}
