package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.playback.PlaybackIssue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.PositionCodec
import libretto.core.SetBy
import libretto.core.Which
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
 * The container over a library of several recordings, with the real stores in a temporary folder
 * (the shelf, a place per recording) and the stand-ins of fake/ for the player and the downloads:
 * the bundled prepared recording "90001" and an audio-only one, "70001", from a description as the
 * catalog will give it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryContainerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val folder = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val files = object : PackFiles {
        override fun list() = folder.list()!!.toList()
        override fun read(name: String) = File(folder, name).takeIf { it.isFile }?.readText()
    }
    private val dispatcher = StandardTestDispatcher()
    private val test = TestScope(dispatcher)
    private val sha1 = "ad782ecdac770fc6eb9a62e44f90873fb97fb26b"

    private val audioOnly = RecordingInfo(
        id = "70001", title = "Short Pieces", authors = listOf("An Author"), readers = listOf("A Reader"),
        parts = listOf(
            PartInfo("one.mp3", "Part One", "https://example.invalid/one.mp3", 60_000, null, null),
            PartInfo("two.mp3", "Part Two", "https://example.invalid/two.mp3", 40_000, 9_000, "b".repeat(40)),
        ),
    )

    private class App(val container: DefaultAppContainer, val player: FakePlayer, val recordings: RecordingLibrary, val downloads: Map<String, Downloads>)

    /** One process of the app over the files in [dir]; ended by cancelling [process]. */
    private fun TestScope.app(
        process: CoroutineScope,
        dir: File = tmp.root,
        wrap: (FakePlayer) -> io.github.andrepaim.libretto.playback.AudiobookPlayer = { it },
        catalog: io.github.andrepaim.libretto.library.Catalog? = null,
        storedListing: ListingStore? = null,
        downloaded: suspend (RecordingInfo) -> BookState.Ready? = { null },
    ): App {
        val source = BookSource.once(files, dispatcher)
        val made = HashMap<String, Downloads>()
        val library = RecordingLibrary(
            scope = process,
            shelfStore = FileShelfStore(File(dir, "library/shelf.json"), dispatcher, process, report = { error(it) }, before = {
                Alpha2Migration.run(dir, (source.load() as? BookState.Ready)?.book?.librivoxId)
            }),
            places = FilePositionStores(File(dir, "places"), dispatcher, process, report = { error(it) }),
            packs = PackSource.bundled { source.load() },
            bundled = { source.load() },
            downloadsFor = { id, _ -> SimulatedDownloads(process).also { made[id] = it } },
            clock = { testScheduler.currentTime },
            storedListing = storedListing,
            downloaded = downloaded,
        )
        val player = FakePlayer()
        val c = if (catalog == null) DefaultAppContainer(library, process, wrap(player), clock = { testScheduler.currentTime })
        else DefaultAppContainer(library, process, wrap(player), clock = { testScheduler.currentTime }, catalog = { _, _ -> catalog })
        advanceUntilIdle()
        return App(c, player, library, made)
    }

    private fun TestScope.process() = CoroutineScope(coroutineContext + Job())

    @Test fun updatedEditionKeepsBundledBooksPlaceAndTakesPrecedenceAfterRestart() = test.run {
        val updatedFiles = object : PackFiles {
            override fun list() = files.list()
            override fun read(name: String) = files.read(name)?.replaceFirst("\"version\": 1", "\"version\": 2")
        }
        val update = io.github.andrepaim.libretto.data.BundledPack.load(updatedFiles) as BookState.Ready
        assertEquals(2, update.installed!!.pack.version)
        val first = process()
        val a = app(first)
        a.container.player.play()
        a.player.advance(5_000)
        advanceUntilIdle()
        launch { a.recordings.activate(update) }
        advanceUntilIdle()
        assertEquals(5_000L, a.player.state.value.positionMs)
        first.cancel()

        val b = app(process(), downloaded = { info -> update.takeIf { info.id == "90001" } })
        val current = b.recordings.opened.value!!.book as BookState.Ready
        assertEquals(2, current.installed!!.pack.version)
        assertEquals(5_000L, b.player.state.value.positionMs)
    }

    @Test fun installWhileOpenKeepsThePlaceAndEnablesTheReader() = test.run {
        val a = app(process())
        val otherFiles = object : PackFiles {
            override fun list() = files.list()
            override fun read(name: String) = files.read(name)?.replace("90001", "70001")
        }
        val ready = io.github.andrepaim.libretto.data.BundledPack.load(otherFiles) as BookState.Ready
        a.recordings.add(RecordingInfo.of(ready.installed!!).copy(prepared = false))
        advanceUntilIdle()
        a.recordings.open("70001")
        advanceUntilIdle()
        assertNull(a.container.books.rulesBook.value?.map)
        a.container.player.play()
        a.player.advance(36_000)
        advanceUntilIdle()
        launch { a.recordings.activate(ready) }
        advanceUntilIdle()
        assertEquals(36_000L, a.player.state.value.positionMs)
        assertNotNull(a.container.books.rulesBook.value?.map)
        assertEquals(2, a.recordings.shelf.value.count { it.recording.prepared })
        a.recordings.open("90001")
        advanceUntilIdle()
        assertEquals("90001", a.player.recording!!.id)
        assertNotNull(a.container.books.rulesBook.value?.map)
    }

    @Test fun lookingAtChaptersOfAnotherRecordingLeavesTheCurrentPlayerAlone() = test.run {
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open(audioOnly.id)
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(6_000)
        advanceUntilIdle()
        val check = launch {
            val preview = requireNotNull(a.recordings.preview("90001"))
            assertEquals("The Lantern", preview.book.book.title)
            assertNull(a.recordings.preview("123456"))
        }
        advanceUntilIdle()
        assertTrue(check.isCompleted && !check.isCancelled)
        assertEquals(audioOnly.id, a.recordings.open.value)
        assertTrue(a.player.state.value.isPlaying)
        assertEquals(6_000L, a.player.state.value.positionMs)
    }

    @Test fun theBuildsRecordingIsOnTheShelfAndOpenAtFirstStart() = test.run {
        val a = app(process())
        assertEquals(listOf("90001"), a.recordings.shelf.value.map { it.recording.id })
        assertEquals("90001", a.recordings.open.value)
        assertTrue(a.recordings.shelf.value.single().recording.prepared)
        assertEquals("The Lantern", (a.container.books.book.value as BookState.Ready).book.title)
        assertEquals("90001", a.player.recording!!.id)
    }

    @Test fun openingAnotherRecordingSavesThePlaceOfTheOneOpenFirstAndLoadsTheOtherAtItsOwnPlace() = test.run {
        File(tmp.root, "places").mkdirs()
        val own = Position(recording = "70001", audio = AudioPlace("70001", 1, "b".repeat(40), 7_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
        File(tmp.root, "places/70001.json").writeText(PositionCodec.encode(own))
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()

        // Listen to the prepared recording a little.
        a.container.player.play()
        a.player.advance(5_000)
        advanceUntilIdle()

        a.recordings.open("70001")
        advanceUntilIdle()
        // The first recording's place was stored at the moment of the switch, from the player.
        val first = PositionCodec.decode(File(tmp.root, "places/90001.json").readText()) as PositionCodec.Decoded.Ok
        assertEquals(AudioPlace("90001", 0, "fe05bcdcdc4928012781a5f1a2a77cbb5398e106", 5_000), first.position.audio)
        // The other is loaded, paused, at its own place, as audio only.
        assertEquals("70001", a.player.recording!!.id)
        assertFalse(a.player.state.value.isPlaying)
        assertEquals(1, a.player.state.value.fileIndex)
        assertEquals(7_000L, a.player.state.value.positionMs)
        val book = (a.container.books.book.value as BookState.Ready)
        assertEquals(ReadAlong.AUDIO_ONLY, book.book.readAlong)
        assertNull(book.installed)
        assertEquals(own, a.container.positions.position.value)
        assertEquals("70001", a.container.books.rulesBook.value?.recording)
        assertNull("no text, so no timing map", a.container.books.rulesBook.value?.map)
    }

    @Test fun anAudioOnlyRecordingPlaysSavesAndResumesAcrossARestart() = test.run {
        val first = process()
        val a = app(first)
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open("70001")
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(12_000)
        a.container.player.pause()
        advanceUntilIdle()
        // Saved with an empty checksum: the catalog gives none for part 1, and it is not on the phone.
        assertEquals(AudioPlace("70001", 0, "", 12_000), a.container.positions.position.value?.audio)
        first.cancel()

        val b = app(process())
        assertEquals("the recording opened last is open again", "70001", b.recordings.open.value)
        assertEquals(0, b.player.state.value.fileIndex)
        assertEquals(12_000L, b.player.state.value.positionMs)
        val item = b.recordings.shelf.value.single { it.recording.id == "70001" }
        assertEquals(12_000L, item.progress.positionMs)
        assertEquals(100_000L, item.progress.durationMs)
        assertNotNull(item.lastPlayedAt)
        // Play goes on from there: the rules do not take the unknown checksum for a changed file.
        b.container.player.play()
        assertEquals(12_000L, b.player.state.value.positionMs)
        assertNull(b.container.player.notice.value)
    }

    @Test fun reachingTheEndMarksTheRecordingFinishedAndTheShelfSaysSo() = test.run {
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open("70001")
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(60_000)
        a.player.advance(40_000)
        advanceUntilIdle()
        assertEquals(PlaybackIssue.RecordingEnded, a.player.issue.value)
        val item = a.recordings.shelf.value.single { it.recording.id == "70001" }
        assertTrue(item.finished)
        assertEquals(1f, item.progress.fraction)
        a.recordings.setFinished("70001", false)
        advanceUntilIdle()
        assertFalse(a.recordings.shelf.value.single { it.recording.id == "70001" }.finished)
    }

    @Test fun theShelfOpensWithoutTheCatalogAndAfterAlpha2() = test.run {
        // Alpha 2 left a place for the bundled book; alpha 3 finds it, and the shelf has the book.
        val alpha2 = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        File(tmp.root, "position.json").writeText(PositionCodec.encode(alpha2))
        val a = app(process())
        assertEquals("90001", a.recordings.open.value)
        assertEquals(alpha2, a.container.positions.position.value)
        assertEquals(1, a.player.state.value.fileIndex)
        assertEquals(42_000L, a.player.state.value.positionMs)
        assertFalse(File(tmp.root, "position.json").exists())
        val item = a.recordings.shelf.value.single()
        assertEquals(150_000L + 42_000, item.progress.positionMs)
    }

    @Test fun eachRecordingHasItsOwnDownloadAndTheOpenOneIsTheBooksDownload() = test.run {
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.startDownload("70001")
        advanceUntilIdle()
        assertEquals(DownloadState.Downloaded, a.recordings.download("70001").value)
        assertEquals("the open recording's download did not move", DownloadState.NotDownloaded, a.container.books.download.value)
        a.recordings.open("70001")
        advanceUntilIdle()
        assertEquals(DownloadState.Downloaded, a.container.books.download.value)
    }

    @Test fun removingARecordingDeletesItsAudioAndKeepsItsPlace() = test.run {
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open("70001")
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(3_000)
        a.container.player.pause()
        advanceUntilIdle()
        a.recordings.remove("70001")
        advanceUntilIdle()
        assertEquals(listOf("90001"), a.recordings.shelf.value.map { it.recording.id })
        assertEquals(1, (a.downloads.getValue("70001") as SimulatedDownloads).deleted)
        assertTrue(File(tmp.root, "places/70001.json").isFile)
    }

    @Test fun whatTheRulesSayAsARecordingIsSwitchedToReachesThePlayerAndOutlivesTheFirstPlay() = test.run {
        // A switch's notice (P21, P23: core issue #7's PartChanged, P17) used to be dropped with the outcome.
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open("70001", Arrival { _, stored, _, _ -> libretto.core.Outcome(stored ?: Position(recording = "70001"), notice = libretto.core.Notice.PartChanged(1)) })
        advanceUntilIdle()
        assertEquals(libretto.core.Notice.PartChanged(1), a.container.player.notice.value)
        a.container.player.play() // Play has nothing to say of its own: the switch's notice stays
        assertEquals(libretto.core.Notice.PartChanged(1), a.container.player.notice.value)
        a.container.player.dismissNotice()
        assertNull(a.container.player.notice.value)
    }

    @Test fun aCorrectedCatalogOfTheSameDateAndCountsIsAskedAgainWhichRecordingsItLists() = test.run {
        // Issue #50: another catalog in use, with the same date and counts, that no longer lists 70001.
        val listed = kotlinx.coroutines.flow.MutableStateFlow(setOf("70001"))
        val state = kotlinx.coroutines.flow.MutableStateFlow(
            io.github.andrepaim.libretto.library.CatalogState(io.github.andrepaim.libretto.library.CatalogSource.Full("2026-11-30"), 1, 1, generation = 1),
        )
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by io.github.andrepaim.libretto.fake.FakeCatalog(this) {
            override val state = state
            override suspend fun listed(recordingId: String) = recordingId in listed.value
            override suspend fun recording(recordingId: String): RecordingInfo? = null
        }
        val a = app(process(), catalog = catalog)
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        assertEquals(emptySet<String>(), a.recordings.listing.value.unlisted)
        assertTrue("70001" in a.recordings.listing.value.judged)
        listed.value = emptySet()
        state.value = state.value.copy(generation = 2)
        advanceUntilIdle()
        assertEquals(setOf("70001"), a.recordings.listing.value.unlisted)
    }

    @Test fun theListingIsKeptForTheWorkerOnlyFromTheSettledCatalogOfEveryRecording() = test.run {
        // Issue #121: what the catalog of every recording says is kept for a worker started without
        // the app; never what the small catalog says (it lists every recording), nor during a take-in.
        val kept = java.util.Collections.synchronizedList(mutableListOf<Listing>())
        val store = object : ListingStore {
            override fun read(): Listing? = kept.lastOrNull()
            override fun write(listing: Listing) { kept += listing }
        }
        val state = kotlinx.coroutines.flow.MutableStateFlow(
            io.github.andrepaim.libretto.library.CatalogState(io.github.andrepaim.libretto.library.CatalogSource.Bundled, 1, 1, generation = 1),
        )
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by io.github.andrepaim.libretto.fake.FakeCatalog(this) {
            override val state = state
            override suspend fun listed(recordingId: String) = state.value.source is io.github.andrepaim.libretto.library.CatalogSource.Bundled
            override suspend fun recording(recordingId: String): RecordingInfo? = null
        }
        val a = app(process(), catalog = catalog, storedListing = store)
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        assertTrue("70001" in a.recordings.listing.value.judged)
        // The full catalog arrives, being taken in: judged in memory, not kept yet.
        state.value = state.value.copy(source = io.github.andrepaim.libretto.library.CatalogSource.Full("2026-11-30"), generation = 2, refresh = io.github.andrepaim.libretto.library.Refresh.Refreshing)
        advanceUntilIdle()
        assertEquals(setOf("70001"), a.recordings.listing.value.unlisted)
        // Settled: kept.
        state.value = state.value.copy(refresh = io.github.andrepaim.libretto.library.Refresh.Idle)
        advanceUntilIdle()
        val written = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(5_000) { while (kept.isEmpty()) kotlinx.coroutines.delay(10); kept.toList() } }
        assertEquals(listOf(Listing(setOf("90001", "70001"), setOf("70001"))), written)
    }

    @Test fun removingTheOpenRecordingLeavesNothingToPlayFromTheLockScreen() = test.run {
        // Review round 1, area A, finding 12. After the open recording is removed, a headset's or
        // the lock screen's Play (the player's own play, not the app's) must not play it.
        val a = app(process())
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        a.recordings.open("70001")
        advanceUntilIdle()
        a.container.player.play()
        a.player.advance(3_000)
        a.container.player.pause()
        advanceUntilIdle()
        a.recordings.remove("70001")
        advanceUntilIdle()
        assertNull("nothing is open", a.recordings.open.value)
        a.player.play() // the media session's Play
        assertFalse("the removed recording does not play", a.player.state.value.isPlaying)
        assertTrue("the player no longer holds it", a.player.recording?.id != "70001" || !a.player.state.value.loaded)
    }

    /** A player paused where Media3 has it: [forced] is the state the service reports; Play's restarts are counted. */
    private class Reported(val fake: FakePlayer) : io.github.andrepaim.libretto.playback.AudiobookPlayer by fake {
        var forced: io.github.andrepaim.libretto.data.PlayerState? = null
        var restarts = 0
        override val state: kotlinx.coroutines.flow.StateFlow<io.github.andrepaim.libretto.data.PlayerState>
            get() = forced?.let { kotlinx.coroutines.flow.MutableStateFlow(it) } ?: fake.state
        override fun skipToFile(fileIndex: Int) {
            restarts++
            fake.skipToFile(fileIndex)
        }
    }

    @Test fun playInAPartTheCatalogGivesNoLengthGoesOnFromWhereThePlayerIs() = test.run {
        // Review round 1, area A, finding 10. LibriVox gives no playtime for some sections; the
        // catalog then says 0 seconds (tools/catalog_build.py). Paused two minutes into such a part
        // (Media3 plays the file whatever its stated length), Play must go on from there.
        val unknownLength = audioOnly.copy(id = "70002", parts = listOf(PartInfo("one.mp3", "Part One", "https://example.invalid/one.mp3", 0, null, null)))
        var reported: Reported? = null
        val a = app(process(), wrap = { Reported(it).also { r -> reported = r } })
        a.recordings.add(unknownLength)
        advanceUntilIdle()
        a.recordings.open("70002")
        advanceUntilIdle()
        val p = reported!!
        p.forced = io.github.andrepaim.libretto.data.PlayerState(loaded = true, fileIndex = 0, positionMs = 120_000, fileDurationsMs = listOf(0L))
        a.container.player.play()
        assertEquals("Play did not start the recording again from its beginning", 0, p.restarts)
    }

    // --- Review round 2, area F: faults found, ignored until their issues are fixed ------------------

    /**
     * #157 (fixed by #88): a recording the catalog no longer lists (#50) still offers its
     * finished files on the phone to recognition (LibraryAudio.of), so a transcript removed, or
     * not finished, can be made again from them, as the removal's confirmation then says.
     */
    @Test fun theFinishedAudioOfARecordingNoLongerListedIsStillThereForItsTranscript() = test.run {
        val listed = kotlinx.coroutines.flow.MutableStateFlow(setOf("70001"))
        val state = kotlinx.coroutines.flow.MutableStateFlow(
            io.github.andrepaim.libretto.library.CatalogState(io.github.andrepaim.libretto.library.CatalogSource.Full("2026-11-30"), 1, 1, generation = 1),
        )
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by io.github.andrepaim.libretto.fake.FakeCatalog(this) {
            override val state = state
            override suspend fun listed(recordingId: String) = recordingId in listed.value
            override suspend fun recording(recordingId: String): RecordingInfo? = null
        }
        val a = app(process(), catalog = catalog)
        a.recordings.add(audioOnly)
        advanceUntilIdle()
        // Part one downloaded and checked.
        val d = a.downloads.getValue("70001") as SimulatedDownloads
        d.setOnPhone(listOf(libretto.core.LocalFile("a".repeat(40), 1_000), null))
        d.start(listOf(io.github.andrepaim.libretto.data.AudioFile("one.mp3", "Part One", 1_000, "a".repeat(40), 60_000)))
        advanceUntilIdle()
        val audio = io.github.andrepaim.libretto.transcripts.LibraryAudio.of(a.recordings)
        fun onPhone(): List<io.github.andrepaim.libretto.transcripts.AudioOnPhone?>? {
            var found: List<io.github.andrepaim.libretto.transcripts.AudioOnPhone?>? = null
            val read = CoroutineScope(coroutineContext + Job()).launch { found = audio.onPhone("70001").first() }
            advanceUntilIdle()
            read.cancel()
            return found
        }
        val listedOnPhone = onPhone()
        assertNotNull("listed: part one is there to be recognised", listedOnPhone?.getOrNull(0))
        // The catalog in use no longer lists it.
        listed.value = emptySet()
        state.value = state.value.copy(generation = 2)
        advanceUntilIdle()
        assertEquals(setOf("70001"), a.recordings.listing.value.unlisted)
        assertEquals("unlisted: the same part is still there", listedOnPhone, onPhone())
    }
}
