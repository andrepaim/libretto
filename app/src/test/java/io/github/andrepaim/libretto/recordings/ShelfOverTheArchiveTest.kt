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
        val shelf = File(tmp.root, "library/shelf.json").readText()
        assertTrue(shelf.contains(archive.url("/${r.id}/${r.id}_1_64kb.mp3")))
        assertTrue(!shelf.contains("w-usher"))
    }
}
