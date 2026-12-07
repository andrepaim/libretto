package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.Fixtures
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.TestArchive
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.ShelfEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The whole real path below the screens for a made-up recording of the catalog: the screens'
 * shelf, the recordings on the phone, the real download and the real audio store, against a local
 * server that stands for the archive at the made-up recording's addresses. Nothing reaches the
 * network.
 */
class ShelfOverTheArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun setUp() {
        archive = TestArchive()
    }

    @After fun tearDown() {
        scope.cancel()
        archive.close()
    }

    @Test fun aRecordingOfTheCatalogIsPutOnTheShelfDownloadedCheckedAndCountedInStorage() = runBlocking {
        val catalog = FakeCatalog(scope, searchDelayMs = 0, audioBase = archive.url("/"))
        val r = catalog.work("w-usher")!!.recordings.single()
        val bytes = Fixtures.bytes(31, 40 * 1024 + 7)
        archive.put("/${r.id}/${r.id}_1_64kb.mp3", bytes, etag = "\"u1\"")

        val store = AudioStore(File(tmp.root, "audio"))
        val transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {})
        val answers = MobileDataAnswers(File(tmp.root, "answers.properties"))
        val recordings = RecordingLibrary(
            scope = scope,
            shelfStore = FileShelfStore(File(tmp.root, "library/shelf.json"), Dispatchers.IO, scope, report = { error(it) }),
            places = FilePositionStores(File(tmp.root, "places"), Dispatchers.IO, scope, report = { error(it) }),
            packs = PackSource { null },
            bundled = { BookState.NoBook },
            downloadsFor = { _, source -> AudioDownloads(source, store, transfer, { NetworkAccess(blocked = false, metered = false) }, answers, scope) },
        )
        val library = ShelfLibrary(scope, recordings, catalog)

        library.download(r.id)
        val done = withTimeout(10_000) { library.shelf.first { s -> s.any { it.recording.id == r.id && it.audio == AudioOnPhone.Downloaded } } }
        val e: ShelfEntry = done.single()
        assertEquals("w-usher", e.work.id)
        assertEquals(bytes.size.toLong(), e.bytesOnPhone)
        assertEquals(bytes.size.toLong(), withTimeout(10_000) { library.storage.first { it.totalBytes > 0 } }.totalBytes)
        val onPhone = File(tmp.root, "audio/${r.id}").listFiles()!!.single { it.name.endsWith(".mp3") }
        assertArrayEquals(bytes, onPhone.readBytes())
        assertTrue(archive.requests.all { it.path!!.startsWith("/${r.id}/") })
        // The shelf on the phone describes the recording by itself, addresses included, with no catalog work id.
        // Written off the main thread after the change: waited for, not read at once.
        val stored = File(tmp.root, "library/shelf.json")
        val shelf = withTimeout(5_000) {
            while (!stored.isFile || !stored.readText().contains(archive.url("/${r.id}/${r.id}_1_64kb.mp3"))) kotlinx.coroutines.delay(10)
            stored.readText()
        }
        assertTrue(!shelf.contains("w-usher"))
    }

    @Test fun aRecordingTheCatalogStopsListingStopsDownloadingAndKeepsWhatIsOnThePhone() = runBlocking {
        // docs/formats.md section 15, "Recordings that disappear" (issue #50).
        val r = RecordingInfo(
            "70011", "Two Parts", listOf("An Author"), emptyList(),
            listOf(PartInfo("a.mp3", null, archive.url("/a.mp3"), 1_000), PartInfo("b.mp3", null, archive.url("/b.mp3"), 1_000)),
        )
        archive.put("/a.mp3", Fixtures.bytes(41, 9_000))
        archive.put("/b.mp3", Fixtures.bytes(42, 200_000))
        archive.slow += "/b.mp3"
        val store = AudioStore(File(tmp.root, "audio"))
        val transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {})
        val answers = MobileDataAnswers(File(tmp.root, "answers.properties"))
        val recordings = RecordingLibrary(
            scope = scope,
            shelfStore = InMemoryShelfStore(Shelf(listOf(StoredRecording(r, addedAt = 1)))),
            places = FilePositionStores(File(tmp.root, "places"), Dispatchers.IO, scope, report = { error(it) }),
            packs = PackSource { null },
            bundled = { BookState.NoBook },
            downloadsFor = { _, source -> AudioDownloads(source, store, transfer, { NetworkAccess(blocked = false, metered = false) }, answers, scope) },
        )
        recordings.judging = true
        recordings.listing.value = Listing(setOf("70011"))
        recordings.startDownload("70011")
        val d = recordings.downloadsOf("70011") as AudioDownloads
        withTimeout(10_000) { d.detail.first { (it.files.getOrNull(1)?.bytesOnPhone ?: 0) > 2_000 } }
        // The catalog no longer lists it: the download stops, and nothing more is asked of the archive.
        recordings.listing.value = Listing(setOf("70011"), setOf("70011"))
        withTimeout(10_000) { d.detail.first { !it.running && !it.queued } }
        kotlinx.coroutines.delay(300)
        val asked = archive.requests.size
        recordings.startDownload("70011")
        kotlinx.coroutines.delay(500)
        assertEquals("nothing more is fetched", asked, archive.requests.size)
        assertTrue("the part under way was not finished", d.detail.value.files[1].state != io.github.andrepaim.libretto.data.PartStatus.VERIFIED)
        assertEquals("the queue would drop it", null, recordings.downloadsOf("70011"))
        // What is on the phone can still be looked at, for its transcripts (issue #88); nothing more is fetched through it.
        assertTrue(recordings.downloadsOnPhone("70011") === d)
        assertEquals(null, recordings.downloadsOnPhone("not on the shelf"))
        // What is on the phone stays, and still plays.
        assertTrue(d.onPhone.value[0] != null)
        assertEquals(store.file(d.detail.value.let { _ -> io.github.andrepaim.libretto.download.DownloadTarget.of(r) }, 0).path, d.pathOf(0))
    }
}
