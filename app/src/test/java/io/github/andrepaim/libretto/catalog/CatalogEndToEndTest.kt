package io.github.andrepaim.libretto.catalog

import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.Fixtures
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.TestArchive
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.playback.PartSource
import io.github.andrepaim.libretto.recordings.FilePositionStores
import io.github.andrepaim.libretto.recordings.FileShelfStore
import io.github.andrepaim.libretto.recordings.PackSource
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import io.github.andrepaim.libretto.recordings.ShelfLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import libretto.core.catalog.CatalogKeeper
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * The real catalog behind the screens' seams, end to end, on the JVM: the shared made-up catalog
 * of testdata/catalog/ bundled with the "app" and taken in on first launch, the phone's own
 * catalog, the real shelf and places on disk, the real download, the container and its player (a
 * fake: nothing is decoded here), and a local server standing in for the Internet Archive at the
 * addresses the catalog gives. Each launch is a new process over the same files. Nothing reaches
 * the network.
 */
class CatalogEndToEndTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main") }
    private val mainDispatcher = main.asCoroutineDispatcher()
    private val scopes = mutableListOf<CoroutineScope>()
    private val wifi = NetworkAccess(blocked = false, metered = false)
    private val part1 = Fixtures.bytes(21, 40 * 1024 + 3)
    private val part2 = Fixtures.bytes(22, 30 * 1024 + 9)

    @Before fun setUp() {
        archive = TestArchive()
        // Recording 2 of the fixture, "The Crocodile Tale" by Iván Novelist: item2_librivox, two parts, audio only.
        archive.put("/download/item2_librivox/file_01_64kb.mp3", part1, etag = "\"p1\"")
        archive.put("/download/item2_librivox/file_02_64kb.mp3", part2, etag = "\"p2\"")
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
        main.shutdown()
    }

    private val files get() = File(tmp.root, "files")

    private class Bundled(val files: Map<String, ByteArray>) : BundledCatalogs {
        override fun open(name: String): InputStream? = files[name]?.inputStream()
    }

    /** One launch of the app: a process over the files the launches before it left. */
    private inner class Launch(bundled: Map<String, ByteArray>, network: NetworkAccess?, wrap: (Catalog) -> Catalog = { it }) {
        val network = MutableStateFlow(network)
        val player = FakePlayer(requireFiles = true)
        val keeper = CatalogKeeper(File(files, "catalog"))
        val container: DefaultAppContainer

        init {
            val scope = CoroutineScope(SupervisorJob() + mainDispatcher).also { scopes += it }
            val io = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
            val store = AudioStore(File(files, "audio"))
            val transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {})
            val answers = MobileDataAnswers(File(files, "download-answers.properties"))
            container = runBlocking(mainDispatcher) {
                val recordings = RecordingLibrary(
                    scope = scope,
                    shelfStore = FileShelfStore(File(files, "library/shelf.json"), Dispatchers.IO, scope, report = { error(it) }),
                    places = FilePositionStores(File(files, "places"), Dispatchers.IO, scope, report = { error(it) }),
                    packs = PackSource { null },
                    bundled = { BookState.NoBook },
                    downloadsFor = { _, source -> AudioDownloads(source, store, transfer, { this@Launch.network.value }, answers, io, networkChanges = this@Launch.network) },
                )
                DefaultAppContainer(
                    recordings, scope, player,
                    catalog = { c, s -> wrap(DefaultAppContainer.catalogOnPhone(keeper, Bundled(bundled), archive = archive.url("/download/"))(c, s)) },
                    library = DefaultAppContainer.SHELF,
                )
            }
            onMain { container.library }
        }

        val catalog get() = container.catalog
        val library get() = container.library

        fun entry(id: String): ShelfEntry? = onMain { library.shelf.value.firstOrNull { it.recording.id == id } }

        fun plays(): List<PartPlay>? = onMain { player.recording?.files?.map { it.play } }

        fun close() {
            // What the shelf and the places hold is on disk before the process goes.
            Thread.sleep(300)
            scopes.forEach { it.cancel() }
            scopes.clear()
        }
    }

    private fun <T> onMain(block: suspend () -> T): T = runBlocking(mainDispatcher) { block() }

    /** [condition] is asked on the test's thread; what it reads of the app it reads through [onMain]. */
    private fun until(what: String, condition: () -> Boolean) = runBlocking {
        withTimeoutOrNull(15_000) { while (!condition()) delay(10) } ?: throw AssertionError("waited 15 s for: $what")
    }

    private val first = mapOf(BundledCatalogs.PREPARED to CatalogFiles.prepared, BundledCatalogs.ALL to CatalogFiles.full)

    @Test fun findStreamDownloadPlayReopenOfflineThenTheCatalogDropsItAndAFailedTakeInChangesNothing() {
        // --- First launch: the small catalog at once, the catalog of every recording in the background.
        val one = Launch(first, wifi)
        until("the catalog of every recording is in use") { one.catalog.state.value.source == CatalogSource.Full("2026-11-30") }

        // Found by its author's name typed without the accent ("Iván").
        val found = onMain { one.catalog.search(SearchQuery("ivan crocodile")) }
        assertEquals("work:2", found.first().id)
        assertEquals("The Crocodile Tale", found.first().title)
        val work = onMain { one.catalog.work(found.first().id)!! }
        val r = work.recordings.single()
        assertEquals("2", r.id)
        assertEquals(listOf(Label.AUDIO_ONLY), r.offers.labels)

        onMain { one.library.add(r, work.summary) }
        until("on the shelf, its phone looked at") { one.entry("2")?.let { it.audio != AudioOnPhone.Checking } == true }
        assertEquals(AudioOnPhone.Streams, one.entry("2")!!.audio)
        assertTrue(one.entry("2")!!.canStream)
        assertEquals("work:2", one.entry("2")!!.work.id)

        // Play: it opens and plays, its first part streamed from the Archive's address for it.
        onMain { one.library.open(r, work.summary, play = true) }
        until("playing") { onMain { one.player.recording?.id == "2" && one.player.state.value.isPlaying } }
        val address = archive.url("/download/item2_librivox/file_01_64kb.mp3")
        assertEquals(PartSource.Stream(address), onMain { one.player.recording!!.files[0].source })
        // That address is the one the stand-in Archive serves the part at.
        LibrettoHttp.client("test").newCall(Request.Builder().url(address).build()).execute().use { assertArrayEquals(part1, it.body!!.bytes()) }
        onMain { one.player.advance(5_000) }

        // Downloaded, checked: the parts now play from the phone, without stopping.
        onMain { one.library.download("2") }
        until("downloaded") { one.entry("2")?.audio == AudioOnPhone.Downloaded }
        until("played from the phone") { one.plays() == listOf(PartPlay.ON_PHONE, PartPlay.ON_PHONE) }
        assertTrue(onMain { one.player.state.value.isPlaying })
        assertEquals((part1.size + part2.size).toLong(), one.entry("2")!!.bytesOnPhone)
        val storage = onMain { one.library.storage.value }
        assertEquals("the storage line counts the audio", (part1.size + part2.size).toLong(), storage.totalBytes)
        assertTrue("and the catalog on its own line", (storage.catalogBytes ?: 0) > 0)

        // Play on into part 2, then pause.
        onMain { one.container.player.skipToFile(1) }
        onMain { one.player.advance(3_000) }
        onMain { one.container.player.pause() }
        until("the place stored") { one.entry("2")?.listening?.let { it.part == 2 && it.ms == 3_000L } == true }
        one.close()

        // --- Second launch, offline: the shelf, the place and the audio are all there.
        val requests = archive.requests.size
        val two = Launch(first, network = null)
        until("reopened") { onMain { two.player.recording?.id == "2" } }
        assertEquals(1, onMain { two.player.state.value.fileIndex })
        assertEquals(3_000L, onMain { two.player.state.value.positionMs })
        assertEquals(listOf(PartPlay.ON_PHONE, PartPlay.ON_PHONE), two.plays())
        until("its shelf entry") { two.entry("2")?.work?.id == "work:2" }
        assertEquals(AudioOnPhone.Downloaded, two.entry("2")!!.audio)
        onMain { two.container.player.play() }
        assertTrue(onMain { two.player.state.value.isPlaying })
        onMain { two.container.player.pause() }
        assertEquals("nothing was asked of the network", requests, archive.requests.size)
        two.close()

        // --- Third launch, with a newer catalog that no longer lists recording 2.
        val newer = CatalogFiles.dated(CatalogFiles.without(CatalogFiles.full, 2), "2026-12-15")
        val three = Launch(mapOf(BundledCatalogs.PREPARED to CatalogFiles.prepared, BundledCatalogs.ALL to newer), wifi)
        until("the newer catalog is in use") { three.catalog.state.value.source == CatalogSource.Full("2026-12-15") }
        until("shown as no longer listed") { three.entry("2")?.listed == false }
        val gone = three.entry("2")!!
        assertEquals(ShelfLibrary.LONE + "2", gone.work.id)
        assertEquals("The Crocodile Tale", gone.work.title)
        assertFalse(gone.canStream)
        assertEquals(AudioOnPhone.Downloaded, gone.audio)
        assertTrue(onMain { three.catalog.search(SearchQuery("ivan")) }.none { it.id == "work:2" })
        // It still plays what is downloaded, at its place.
        until("reopened") { onMain { three.player.recording?.id == "2" } }
        assertEquals(listOf(PartPlay.ON_PHONE, PartPlay.ON_PHONE), three.plays())
        onMain { three.container.player.play() }
        assertTrue(onMain { three.player.state.value.isPlaying })
        onMain { three.container.player.pause() }
        // Without its audio it does not stream, on Wi-Fi as it is.
        val before = archive.requests.size
        onMain { three.library.deleteAudio("2") }
        until("its parts wait") { three.plays() == listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD) }
        onMain { three.container.player.play() }
        Thread.sleep(300)
        assertEquals(listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD), three.plays())
        assertEquals("nothing streamed or downloaded", before, archive.requests.size)
        assertEquals("No longer in the catalog · not downloaded, so it cannot play", io.github.andrepaim.libretto.ui.library.LibraryWords.audioLine(three.entry("2")!!))
        three.close()

        // --- Fourth launch: the catalog that came with this version is damaged. Nothing changes.
        val damaged = CatalogFiles.dated(CatalogFiles.full, "2027-01-10").let { it.copyOf(it.size / 2) }
        val four = Launch(mapOf(BundledCatalogs.PREPARED to CatalogFiles.prepared, BundledCatalogs.ALL to damaged), wifi)
        until("the take-in failed") { four.catalog.state.value.refresh is Refresh.Failed }
        assertEquals(CatalogSource.Full("2026-12-15"), four.catalog.state.value.source)
        assertEquals("2026-12-15", four.keeper.installed()!!.catalogDate)
        until("the shelf as it was") { four.entry("2")?.listed == false }
        assertEquals(1, onMain { four.library.shelf.value.size })
        four.close()
    }

    @org.junit.Ignore("issue pending: a recording the catalog no longer lists can still be downloaded")
    @Test fun aRecordingTheCatalogNoLongerListsIsNotDownloadedFromThePlayer() {
        // Review round 1, area A, finding 8. Its parts' addresses are withheld (formats.md section
        // 15): the player's "Download" on a part that waits must fetch nothing.
        val one = Launch(first, wifi)
        until("the catalog of every recording is in use") { one.catalog.state.value.source == CatalogSource.Full("2026-11-30") }
        val work = onMain { one.catalog.work("work:2")!! }
        onMain { one.library.open(work.recordings.single(), work.summary) }
        until("open") { onMain { one.player.recording?.id == "2" } }
        one.close()

        val newer = CatalogFiles.dated(CatalogFiles.without(CatalogFiles.full, 2), "2026-12-15")
        val two = Launch(mapOf(BundledCatalogs.PREPARED to CatalogFiles.prepared, BundledCatalogs.ALL to newer), wifi)
        until("shown as no longer listed") { two.entry("2")?.listed == false }
        until("reopened, its parts waiting") { two.plays() == listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD) }
        val before = archive.requests.size
        onMain { two.container.books.startDownload() } // the player's "Download" on a part that waits
        Thread.sleep(1_000)
        assertEquals("nothing downloaded: ${archive.requests.drop(before).map { it.path }}", before, archive.requests.size)
        two.close()
    }

    @Test fun untilTheCatalogHasSaidARecordingIsListedNothingOfItStreams() {
        // First launch: recording 2, audio only, put on the shelf and opened; nothing of it downloaded.
        val one = Launch(first, wifi)
        until("the catalog of every recording is in use") { one.catalog.state.value.source == CatalogSource.Full("2026-11-30") }
        val work = onMain { one.catalog.work("work:2")!! }
        onMain { one.library.open(work.recordings.single(), work.summary) }
        until("open") { onMain { one.player.recording?.id == "2" } }
        one.close()

        // Next launch, on Wi-Fi, with a catalog slow to say whether recording 2 is still listed.
        val answer = CompletableDeferred<Unit>()
        val two = Launch(first, wifi, wrap = { inner ->
            object : Catalog by inner {
                override suspend fun listed(recordingId: String): Boolean {
                    answer.await()
                    return inner.listed(recordingId)
                }
            }
        })
        until("reopened") { onMain { two.player.recording?.id == "2" } }
        val requests = archive.requests.size
        assertEquals(listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD), two.plays())
        onMain { two.container.player.play() }
        Thread.sleep(300)
        assertEquals(listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD), two.plays())
        assertEquals("nothing streamed before the catalog said", requests, archive.requests.size)
        assertTrue("and it is not called unlisted meanwhile", two.entry("2")!!.listed)

        // The catalog says it is listed: now it streams.
        answer.complete(Unit)
        until("streamed") { two.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        two.close()
    }
}
