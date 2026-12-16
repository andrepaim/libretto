package io.github.andrepaim.libretto.ui.work

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.StartAt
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The work page as its view model sees it: the recordings with their labels and actions, the place, Play and P32's chooser. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkViewModelTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private class Rig(scope: TestScope) {
        val catalog = FakeCatalog(scope.backgroundScope, searchDelayMs = 0)
        val library = FakeLibrary(scope.backgroundScope, stepMs = 100, clock = { scope.testScheduler.currentTime })
        val vm = WorkViewModel(catalog, library)
        val ui get() = vm.state.value as WorkUiState.Ready
    }

    private fun TestScope.rig(): Rig {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return Rig(this)
    }

    private fun TestScope.settle(ms: Long = 1) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun theRecordingsAreListedMostListenedFirstEachWithItsOwnLabels() = runTest {
        val r = rig()
        r.vm.show("w-frankenstein")
        settle()
        assertEquals(listOf("Reader D", "Reader E", "Reader F"), r.ui.rows.map { it.recording.readers.first() })
        assertEquals(listOf(listOf(Label.TEXT_AVAILABLE, Label.TRANSCRIPT), listOf(Label.TRANSCRIPT), listOf(Label.AUDIO_ONLY)), r.ui.rows.map { it.labels })
        assertTrue("the first is chosen", r.ui.rows[0].selected)
        assertEquals(WorkPrimary.PLAY, r.ui.primary)
        assertTrue(r.ui.place.isEmpty())
        assertEquals(listOf(RecordingAction.ADD, RecordingAction.DOWNLOAD), r.ui.rows[0].actions)
    }

    @Test fun aNewListenerGetsThePreparedRecordingEvenWhenAnotherRanksFirst() = runTest {
        val r = rig()
        val w = r.catalog.work("w-frankenstein")!!
        val rows = w.recordings.mapIndexed { i, row -> row.copy(offers = row.offers.copy(readAlong = i == 1)) }
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by r.catalog {
            override suspend fun work(id: String) = w.copy(recordings = rows)
        }
        val vm = WorkViewModel(catalog, r.library)
        vm.show(w.summary.id)
        settle()
        assertEquals(rows[1].id, (vm.state.value as WorkUiState.Ready).selected.recording.id)
        vm.select(rows[0].id)
        settle()
        assertEquals(rows[0].id, (vm.state.value as WorkUiState.Ready).selected.recording.id)
    }

    @Test fun aWorkTheCatalogNoLongerHasSaysSo() = runTest {
        val r = rig()
        r.vm.show("w-gone")
        settle()
        assertEquals(WorkUiState.Gone, r.vm.state.value)
    }

    @Test fun theWorkIsLookedUpAgainWhenTheCatalogChangesOver() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val state = kotlinx.coroutines.flow.MutableStateFlow(fake.state.value)
        var has = false
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by fake {
            override val state = state
            override suspend fun work(id: String) = if (has) fake.work(id) else null
        }
        val vm = WorkViewModel(catalog, FakeLibrary(backgroundScope))
        vm.show("w-frankenstein")
        settle()
        assertEquals(WorkUiState.Gone, vm.state.value)
        has = true
        state.value = state.value.copy(source = io.github.andrepaim.libretto.library.CatalogSource.Full("2026-11-30"))
        settle()
        assertEquals("w-frankenstein", (vm.state.value as WorkUiState.Ready).work.id)
    }

    @Test fun addingDownloadingAndRemovingARecording() = runTest {
        val r = rig()
        r.vm.show("w-crocodile")
        settle()
        val b = r.ui.rows[1].recording.id
        r.vm.act(b, RecordingAction.ADD)
        settle()
        assertEquals(listOf(RecordingAction.DOWNLOAD, RecordingAction.REMOVE), r.ui.rows[1].actions)
        r.vm.act(b, RecordingAction.DOWNLOAD)
        settle(150)
        assertTrue(r.ui.rows[1].entry!!.audio is AudioOnPhone.Downloading)
        assertEquals(listOf(RecordingAction.PAUSE, RecordingAction.CANCEL, RecordingAction.REMOVE), r.ui.rows[1].actions)
        settle(1_000)
        assertEquals(AudioOnPhone.Downloaded, r.ui.rows[1].entry!!.audio)
        r.vm.act(b, RecordingAction.REMOVE)
        settle()
        assertNull(r.ui.rows[1].entry)
    }

    @Test fun playOpensTheChosenRecordingAndThePlaceIsShownAfterwards() = runTest {
        val r = rig()
        r.vm.show("w-crocodile")
        settle()
        assertTrue(r.vm.primary())
        settle()
        assertEquals(r.ui.rows[0].recording.id, r.library.opened.value)
        assertEquals(listOf("Reader A · Part 1 · 0:00 · 1 h 31 min left"), r.ui.place)
        assertEquals(WorkPrimary.RESUME, r.ui.primary)
    }

    @Test fun movingToARecordingWithoutTimingsAsksWhereItStarts() = runTest {
        val r = rig()
        r.vm.show("w-alice")
        settle()
        val a = r.ui.rows[0].recording
        r.library.open(a, r.ui.work.summary, StartAt.Part(2))
        settle()
        val b = r.ui.rows[1].recording
        r.vm.select(b.id)
        settle()
        assertFalse("not opened yet", r.vm.primary())
        settle()
        val chooser = r.ui.chooser!!
        assertEquals("Reader B", chooser.readerName)
        assertEquals("Chapter 2: The Pool of Tears", chooser.parts[1].title)
        assertEquals(a.id, r.library.opened.value)
        r.vm.choose(StartAt.Part(2))
        settle()
        assertNull(r.ui.chooser)
        assertEquals(b.id, r.library.opened.value)
        assertEquals(ListeningPlace(2, "Chapter 2: The Pool of Tears", 0), r.library.shelf.value.first().listening)
        // The place shown is now the one played last; Reader A's is kept on the shelf.
        assertTrue(r.ui.place.single().startsWith("Reader B · Chapter 2"))
        assertEquals(2, r.library.shelf.value.first { it.recording.id == a.id }.listening!!.part)
    }

    @Test fun aRecordingWithItsOwnPlaceResumesWithoutAsking() = runTest {
        val r = rig()
        r.vm.show("w-alice")
        settle()
        val (a, b) = r.ui.rows.map { it.recording }
        r.library.open(b, r.ui.work.summary, StartAt.Part(3))
        r.library.open(a, r.ui.work.summary)
        settle()
        r.vm.select(b.id)
        settle()
        assertEquals(WorkPrimary.RESUME, r.ui.primary)
        assertTrue(r.vm.primary())
        assertEquals(b.id, r.library.opened.value)
    }

    /**
     * The work's details and the shelf's work of each recording are looked up again separately
     * when the catalog changes over. Between the two, the shelf can still put the recording played
     * last in a work whose new details no longer list it; `ready()` takes it as the one chosen
     * without checking, no row is selected, and `rows.first { it.selected }` throws.
     */
    @Test fun theRecordingPlayedLastLeavingTheWorkLeavesARowChosen() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val whole = fake.work("w-frankenstein")!!
        val movedOut = whole.recordings.last()
        // The catalog's new grouping: the recording is no longer in this work.
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by fake {
            override suspend fun work(id: String) = if (id == whole.id) whole.copy(recordings = whole.recordings - movedOut) else fake.work(id)
        }
        // The shelf as it was: the recording, played last and open, still in that work.
        val entry = io.github.andrepaim.libretto.library.ShelfEntry(
            movedOut, whole.summary, AudioOnPhone.Streams, 0, ListeningPlace(1, "Letter 1", 10_000), lastOpenedAt = 1,
        )
        val shelf = kotlinx.coroutines.flow.MutableStateFlow(listOf(entry))
        val opened = kotlinx.coroutines.flow.MutableStateFlow<String?>(movedOut.id)
        val library = object : io.github.andrepaim.libretto.library.Library by FakeLibrary(backgroundScope) {
            override val shelf = shelf
            override val opened = opened
        }
        val vm = WorkViewModel(catalog, library)
        vm.show(whole.id)
        settle()
        val ui = vm.state.value as WorkUiState.Ready
        assertEquals(1, ui.rows.count { it.selected })
        assertTrue(ui.rows.none { it.recording.id == movedOut.id })
    }
}
