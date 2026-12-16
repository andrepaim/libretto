package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.WaitReason
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.work.WorkUiState
import io.github.andrepaim.libretto.ui.work.WorkViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.SetBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The screens' shelf over the recordings on the phone and the made-up catalog with the build's
 * recording in it ("90001", the test pack, leading "The Crocodile"): the real stores in a temporary
 * folder, the stand-ins of fake/ for the player and the downloads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShelfLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val folder = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val files = object : PackFiles {
        override fun list() = folder.list()!!.toList()
        override fun read(name: String) = File(folder, name).takeIf { it.isFile }?.readText()
    }
    private val dispatcher = StandardTestDispatcher()
    private val test = TestScope(dispatcher)
    private val bothOnPhone = listOf(LocalFile("fe05bcdcdc4928012781a5f1a2a77cbb5398e106", 1_200_000), LocalFile("ad782ecdac770fc6eb9a62e44f90873fb97fb26b", 800_000))

    private class App(val container: DefaultAppContainer, val player: FakePlayer, val recordings: RecordingLibrary, val shelfStore: ShelfStore) {
        val library get() = container.library
        val catalog: Catalog get() = container.catalog
    }

    private fun TestScope.app(
        shelf: Shelf = Shelf(),
        clock: () -> Long = { testScheduler.currentTime },
        catalog: (Catalog) -> Catalog = { it },
    ): App {
        val process = CoroutineScope(coroutineContext + Job())
        val source = BookSource.once(files, dispatcher)
        val store = InMemoryShelfStore(shelf)
        val recordings = RecordingLibrary(
            scope = process,
            shelfStore = store,
            places = FilePositionStores(File(tmp.root, "places"), dispatcher, process, report = { error(it) }),
            packs = PackSource.bundled { source.load() },
            bundled = { source.load() },
            downloadsFor = { id, _ ->
                if (id == "90001") SimulatedDownloads(process, initial = DownloadState.Downloaded, onPhone = bothOnPhone)
                else SimulatedDownloads(process, stepMs = 10)
            },
            clock = clock,
        )
        val player = FakePlayer()
        val c = DefaultAppContainer(
            recordings, process, player, clock = clock,
            catalog = { cc, s -> catalog(FakeCatalog(s, searchDelayMs = 0, bundled = { cc.recordings.bundledInfo() })) },
            library = DefaultAppContainer.SHELF,
        )
        c.library // made
        advanceUntilIdle()
        return App(c, player, recordings, store)
    }

    private fun App.work(id: String) = runBlocking { catalog.work(id)!! }

    private fun App.entry(id: String) = library.shelf.value.single { it.recording.id == id }

    @Test fun aRecordingHasOneNameAndOneCoverEverywhereTheCatalogsWhenItKnowsIt() = test.run {
        // The catalog names the build's recording otherwise than its pack does ("Lantern" there):
        // LibriVox's title with the article it drops.
        val named: (Catalog) -> Catalog = { inner ->
            object : Catalog by inner {
                override suspend fun recording(recordingId: String) =
                    inner.recording(recordingId)?.let { if (recordingId == "90001") it.copy(title = "The Lit Lantern") else it }
            }
        }
        val a = app(catalog = named)
        // Home's Continue card, the player and the reader take the open book's title.
        assertEquals("The Lit Lantern", (a.container.books.book.value as BookState.Ready).book.title)
        // My books' row: the same name, and the cover of the same key as Home's (the LibriVox id).
        val e = a.entry("90001")
        assertEquals("The Lit Lantern", e.work.title)
        assertEquals("90001", e.work.coverKey)
        assertEquals("kept on the shelf", "The Lit Lantern", a.shelfStore.shelf.value["90001"]!!.recording.title)

        // The next launch, before any catalog has said anything: the name kept on the shelf, also for the player.
        val shelf = a.shelfStore.shelf.value
        val b = app(shelf = shelf, catalog = { inner -> object : Catalog by inner { override suspend fun recording(recordingId: String) = null } })
        assertEquals("The Lit Lantern", (b.container.books.book.value as BookState.Ready).book.title)
        assertEquals("The Lit Lantern", b.player.recording!!.title)
    }

    @Test fun theShelfIsTheRealOneAndAnEntrysWorkIsLookedUpInTheCatalog() = test.run {
        val a = app()
        val e = a.entry("90001")
        assertEquals(FakeCatalog.BUNDLED_WORK, e.work.id)
        assertEquals("the work is named after the build's recording", "The Lantern", e.work.title)
        assertTrue(e.recording.offers.readAlong)
        assertEquals(AudioOnPhone.Downloaded, e.audio)
        assertEquals("90001", a.library.opened.value)
        // The catalog's work of the build's recording lists it first, read-along ready, with audio-only recordings beside it.
        val croc = a.work(FakeCatalog.BUNDLED_WORK)
        assertEquals("90001", croc.recordings.first().id)
        assertTrue(croc.recordings.first().offers.readAlong)
        assertTrue(croc.recordings.drop(1).isNotEmpty() && croc.recordings.drop(1).all { it.offers.audioOnly })
    }

    @Test fun openingARecordingFromTheCatalogPutsItOnTheShelfAndPlaysItThroughTheRealPlayer() = test.run {
        val a = app()
        val work = a.work("w-underground")
        val r = work.recordings[1]
        a.library.open(r, work.summary)
        advanceUntilIdle()
        assertEquals(r.id, a.library.opened.value)
        assertEquals(r.id, a.player.recording!!.id)
        val book = (a.container.books.book.value as BookState.Ready).book
        assertEquals(ReadAlong.AUDIO_ONLY, book.readAlong)
        assertEquals("Notes from Underground", book.title)
        val e = a.entry(r.id)
        assertEquals("w-underground", e.work.id)
        assertEquals(AudioOnPhone.Streams, e.audio)
        assertFalse(e.recording.offers.readAlong)
        // What the shelf keeps of it is the phone's own description, with no catalog work id.
        assertEquals(r.partCount, a.shelfStore.shelf.value[r.id]!!.recording.parts.size)
    }

    @Test fun playOnTheWorkPageOpensTheRecordingAndStartsPlayingIt() = test.run {
        val a = app()
        val work = a.work("w-white-nights")
        val r = work.recordings[0]
        a.library.open(r, work.summary, play = true)
        advanceUntilIdle()
        assertEquals(r.id, a.player.recording!!.id)
        assertTrue("it plays", a.player.state.value.isPlaying)
        // Play on the recording already open plays it too.
        a.container.player.pause()
        advanceUntilIdle()
        a.library.open(r, work.summary, play = true)
        advanceUntilIdle()
        assertTrue(a.player.state.value.isPlaying)
    }

    @Test fun aPartChosenForTheRecordingAlreadyOpenIsWhereItPlaysFromP32() = test.run {
        val a = app()
        val work = a.work("w-white-nights")
        val r = work.recordings[0]
        a.library.open(r, work.summary)
        advanceUntilIdle()
        assertEquals(0, a.player.state.value.fileIndex)
        a.library.open(r, work.summary, StartAt.Part(3), play = true)
        advanceUntilIdle()
        assertEquals(2, a.player.state.value.fileIndex)
        assertEquals(0L, a.player.state.value.positionMs)
        assertTrue(a.player.state.value.isPlaying)
        assertEquals(AudioPlace(r.id, 2, "", 0), a.container.positions.position.value!!.audio)
    }

    @Test fun chapterOffsetsSurviveFirstOpenAndJumpsOnTheSameRecording() = test.run {
        val a = app()
        val work = a.work("w-white-nights")
        val r = work.recordings.first()
        a.library.open(r, work.summary, StartAt.Part(2, 5400), play = true)
        advanceUntilIdle()
        assertEquals(1, a.player.state.value.fileIndex)
        assertEquals(5400L, a.player.state.value.positionMs)
        assertTrue(a.player.state.value.isPlaying)
        val undo = io.github.andrepaim.libretto.ui.AudioReturn.capture(a.container, r.id)!!
        a.library.open(r, work.summary, StartAt.Part(2, 14320), play = true)
        advanceUntilIdle()
        assertEquals(14320L, a.player.state.value.positionMs)
        assertEquals(14320L, a.container.positions.position.value!!.audio!!.ms)
        undo.restore(a.container)
        advanceUntilIdle()
        assertEquals(5400L, a.player.state.value.positionMs)
        assertTrue(a.player.state.value.isPlaying)
        a.container.player.pause()
        advanceUntilIdle()
        val paused = io.github.andrepaim.libretto.ui.AudioReturn.capture(a.container, r.id)!!
        a.container.player.jumpTo(0, 3010, play = true)
        advanceUntilIdle()
        assertTrue(a.player.state.value.isPlaying)
        paused.restore(a.container)
        advanceUntilIdle()
        assertFalse(a.player.state.value.isPlaying)
        assertEquals(5400L, a.player.state.value.positionMs)
        val other = a.work("w-underground")
        a.library.open(other.recordings.first(), other.summary, play = true)
        advanceUntilIdle()
        undo.restore(a.container)
        advanceUntilIdle()
        assertEquals(0L, a.player.state.value.positionMs)
    }

    @Test fun downloadPauseAndDeleteActOnTheRecordingsOwnDownload() = test.run {
        val a = app()
        val work = a.work("w-white-nights")
        val r = work.recordings[0]
        a.library.download(r.id)
        advanceUntilIdle()
        assertEquals("a download puts it on the shelf", AudioOnPhone.Downloaded, a.entry(r.id).audio)
        a.library.deleteAudio(r.id)
        advanceUntilIdle()
        assertEquals(AudioOnPhone.Streams, a.entry(r.id).audio)
        a.library.remove(r.id)
        advanceUntilIdle()
        assertTrue(a.library.shelf.value.none { it.recording.id == r.id })
    }

    @Test fun theListeningPlaceAndTheWholeBooksProgressAreTheRecordingsOwn() = test.run {
        val a = app()
        val work = a.work("w-white-nights")
        val r = work.recordings[0]
        a.library.open(r, work.summary)
        advanceUntilIdle()
        a.library.open(a.work(FakeCatalog.BUNDLED_WORK).recordings[0], a.work(FakeCatalog.BUNDLED_WORK).summary)
        advanceUntilIdle()
        assertEquals("the open recording leads the shelf", "90001", a.library.shelf.value.first().recording.id)
        a.library.open(r, work.summary)
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(12_000)
        a.container.player.pause()
        advanceUntilIdle()
        val e = a.entry(r.id)
        assertEquals(ListeningPlace(1, "Chapter 1", 12_000), e.listening)
        assertEquals(12_000L, e.bookPositionMs)
        assertEquals(r.durationMs - 12_000, e.leftMs)
        assertEquals("played last, first on the shelf", r.id, a.library.shelf.value.first().recording.id)
    }

    @Test fun anEntryTheCatalogNoLongerHasStillShowsAndPlays() = test.run {
        val gone = RecordingInfo(
            id = "70001", title = "Short Pieces", authors = listOf("An Author"), readers = listOf("A Reader"),
            parts = listOf(PartInfo("one.mp3", "Part One", "https://example.invalid/one.mp3", 60_000), PartInfo("two.mp3", "Part Two", "https://example.invalid/two.mp3", 40_000)),
        )
        val a = app(Shelf(listOf(StoredRecording(gone, addedAt = 0))))
        val e = a.entry("70001")
        assertEquals(ShelfLibrary.LONE + "70001", e.work.id)
        assertEquals("Short Pieces", e.work.title)
        assertEquals("An Author", e.work.author)
        a.library.open(e.recording, e.work)
        advanceUntilIdle()
        assertEquals("70001", a.player.recording!!.id)
    }

    @Test fun switchingToARecordingWithoutTimingsKeepsTheTextPlaceAndStartsAtThePartChosenP32() = test.run {
        val a = app()
        // Listen to the prepared recording: its linked file moves the audio and the text place (P4).
        a.container.player.play()
        a.player.advance(5_000)
        a.container.player.pause()
        advanceUntilIdle()
        val before = a.recordings.shelf.value.single { it.recording.id == "90001" }.place!!
        val text = assertNotNull(before.text).let { before.text!! }
        val croc = a.work(FakeCatalog.BUNDLED_WORK)
        val other = croc.recordings[1]

        a.library.open(other, croc.summary, StartAt.Part(2))
        advanceUntilIdle()
        assertEquals(other.id, a.library.opened.value)
        val now = a.container.positions.position.value!!
        assertEquals(AudioPlace(other.id, 1, "", 0), now.audio)
        assertEquals("the text place does not change", text, now.text)
        assertEquals(SetBy.SWITCHING, now.lastSet?.by)
        assertEquals(1, a.player.state.value.fileIndex)
        assertEquals(0L, a.player.state.value.positionMs)
        // The recording switched from keeps its own place.
        assertEquals(before.audio, a.recordings.shelf.value.single { it.recording.id == "90001" }.place!!.audio)
    }

    @Test fun afterASwitchWhilePlayingTheWorkPageShowsAndResumesTheRecordingSwitchedTo() = test.run {
        // A clock that moves on at every reading, so that the switch's last save of the recording
        // switched from comes after the recording switched to was put on the shelf, as on a phone.
        var now = 0L
        val a = app(clock = { testScheduler.currentTime + ++now })
        Dispatchers.setMain(dispatcher)
        try {
            a.container.player.play()
            a.player.advance(5_000)
            advanceUntilIdle()
            val croc = a.work(FakeCatalog.BUNDLED_WORK)
            val other = croc.recordings[1]
            // Switched while playing, as from the player's menu.
            a.library.open(other, croc.summary, StartAt.Part(2))
            advanceUntilIdle()
            assertEquals(other.id, a.library.opened.value)

            val page = WorkViewModel(a.catalog, a.library)
            page.show(FakeCatalog.BUNDLED_WORK)
            advanceUntilIdle()
            val ui = page.state.value as WorkUiState.Ready
            assertEquals("the place is the open recording's", io.github.andrepaim.libretto.ui.library.LibraryWords.placeLines(a.entry(other.id)), ui.place)
            assertEquals("Resume plays the open recording", other.id, ui.rows.single { it.selected }.recording.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun switchingBackFindsEachRecordingsOwnLatestPlaceP34() = test.run {
        val a = app()
        a.container.player.play()
        a.player.advance(5_000)
        a.container.player.pause()
        advanceUntilIdle()
        val text = a.container.positions.position.value!!.text!!
        val croc = a.work(FakeCatalog.BUNDLED_WORK)
        val prepared = croc.recordings[0]
        val other = croc.recordings[1]
        a.library.open(other, croc.summary, StartAt.Part(2))
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(7_000)
        a.container.player.pause()
        advanceUntilIdle()

        // Back to the prepared recording: it has a timing map and there is a text place, so audio(t) (P34).
        a.library.open(prepared, croc.summary)
        advanceUntilIdle()
        assertEquals("90001", a.library.opened.value)
        val back = a.container.positions.position.value!!
        assertEquals(text, back.text)
        assertEquals(0, back.audio!!.file)
        // audio(t): the text place's sentence (here a heading never read aloud, so the first timed one after it, P17),
        // not the audio place remembered from before the switch.
        assertEquals(SetBy.SWITCHING, back.lastSet?.by)
        assertTrue("from the text place, not the remembered 0:05: $back", back.audio!!.ms != 5_000L)
        assertEquals(0, a.player.state.value.fileIndex)
        assertEquals(back.audio!!.ms, a.player.state.value.positionMs)

        // And to the other again: no timings, so its own remembered audio place (P34).
        a.library.open(other, croc.summary)
        advanceUntilIdle()
        assertEquals(AudioPlace(other.id, 1, "", 7_000), a.container.positions.position.value!!.audio)
        assertEquals(1, a.player.state.value.fileIndex)
        assertEquals(7_000L, a.player.state.value.positionMs)
    }

    @Test fun openingARecordingOfAnotherWorkIsNotASwitchItOpensAtItsOwnPlace() = test.run {
        val a = app()
        a.container.player.play()
        a.player.advance(5_000)
        a.container.player.pause()
        advanceUntilIdle()
        val work = a.work("w-white-nights")
        a.library.open(work.recordings[0], work.summary)
        advanceUntilIdle()
        val p = a.container.positions.position.value
        assertNull("nothing carried over from another work", p?.text)
        assertNull(p?.audio)
    }

    @Test fun everyDownloadStateIsWordedForTheScreensOfTheLibrary() {
        assertEquals(AudioOnPhone.Checking, ShelfLibrary.audioOf(DownloadState.Checking))
        assertEquals(AudioOnPhone.Streams, ShelfLibrary.audioOf(DownloadState.NotDownloaded))
        assertEquals(AudioOnPhone.Downloading(1, 4, 10, 40), ShelfLibrary.audioOf(DownloadState.Downloading(1, 4, 10, 40)))
        assertEquals(AudioOnPhone.Waiting(true, 1, 4, 10, 40), ShelfLibrary.audioOf(DownloadState.Waiting(WaitReason.WIFI, 1, 4, 10, 40)))
        assertEquals(AudioOnPhone.Waiting(false, 1, 4, 10, 40), ShelfLibrary.audioOf(DownloadState.Waiting(WaitReason.NETWORK, 1, 4, 10, 40)))
        assertEquals(AudioOnPhone.AskMobileData(30, 1, 4), ShelfLibrary.audioOf(DownloadState.AskMobileData(30, 1, 4)))
        assertEquals(AudioOnPhone.Downloaded, ShelfLibrary.audioOf(DownloadState.Downloaded))
        assertEquals(AudioOnPhone.Paused(2, 4, 20, 40), ShelfLibrary.audioOf(DownloadState.Partly(2, 4, 20, 40, null)))
        assertEquals(
            AudioOnPhone.Failed(AudioProblem.NO_SPACE, true, 2, 4),
            ShelfLibrary.audioOf(DownloadState.Partly(2, 4, 20, 40, DownloadProblem.NoSpace(listOf(2), 100))),
        )
        assertEquals(AudioOnPhone.Failed(AudioProblem.GONE, false, 0, 0), ShelfLibrary.audioOf(DownloadState.Failed(DownloadProblem.ArchiveAnswered(listOf(0), 404))))
        assertEquals(AudioOnPhone.Failed(AudioProblem.NO_ADDRESS, false, 0, 0), ShelfLibrary.audioOf(DownloadState.Failed(DownloadProblem.NoList(null))))
        assertEquals(AudioProblem.CONNECTION, ShelfLibrary.problemOf(DownloadProblem.ArchiveBusy(listOf(0), null)))
        assertEquals(AudioProblem.NOT_THE_AUDIO, ShelfLibrary.problemOf(DownloadProblem.NotTheAudio(listOf(0), DownloadProblem.Mismatch.CHECKSUM)))
    }
}
