package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.DownloadQueue
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.Fixtures
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.NotYet
import io.github.andrepaim.libretto.download.RunOutcome
import io.github.andrepaim.libretto.download.TestArchive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Issue #121 (review round 2, area A, finding 8): the download worker, which WorkManager may start
 * in a process with no catalog open, fetches nothing of a recording whose listing it does not know,
 * and goes by the listing the app kept for this build (docs/formats.md section 19).
 */
class WorkerListingTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val scopes = mutableListOf<CoroutineScope>()

    @Before fun setUp() {
        archive = TestArchive()
        archive.put("/a.mp3", Fixtures.bytes(51, 9_000))
        archive.put("/b.mp3", Fixtures.bytes(52, 7_000))
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
    }

    private val r get() = RecordingInfo(
        "70021", "Two Parts", listOf("An Author"), emptyList(),
        listOf(PartInfo("a.mp3", null, archive.url("/a.mp3"), 1_000), PartInfo("b.mp3", null, archive.url("/b.mp3"), 1_000)),
    )

    private val listingFile get() = File(tmp.root, FileListingStore.FILE)
    private val queueFile get() = File(tmp.root, "download-queue.txt")

    /** What a process the worker started has: the shelf, the places, the queue read from its file; no container, no catalog. */
    private inner class WorkerProcess(build: String = "b1") {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val store = AudioStore(File(tmp.root, "audio"))
        // The queue first: the library starts its work at once, on another thread, and that work
        // asks for the queue. The queue asks for the library only when it runs.
        lateinit var recordings: RecordingLibrary
        val queue: DownloadQueue = DownloadQueue(queueFile, scope, { NetworkAccess(blocked = false, metered = false) }, runner = null) { id -> recordings.downloadsOf(id) as? AudioDownloads }
        init {
            recordings = RecordingLibrary(
                scope = scope,
                shelfStore = InMemoryShelfStore(Shelf(listOf(StoredRecording(r, addedAt = 1)))),
                places = FilePositionStores(File(tmp.root, "places"), Dispatchers.IO, scope, report = {}),
                packs = PackSource { null },
                bundled = { BookState.NoBook },
                downloadsFor = { id, source ->
                    AudioDownloads(
                        source, store, FileTransfer(LibrettoHttp.client("test"), sleep = {}), { NetworkAccess(blocked = false, metered = false) },
                        MobileDataAnswers(File(tmp.root, "answers.properties")), scope, queue.backgroundFor(id),
                    )
                },
                storedListing = FileListingStore(listingFile, build),
            )
        }

        fun run(): RunOutcome = runBlocking {
            withTimeout(5_000) { queue.queued.first { it.isNotEmpty() } }
            withTimeout(10_000) { queue.runAll(retry = false) }
        }
    }

    @Test fun withoutAKeptListingNothingIsFetchedAndTheRecordingStaysQueued() {
        queueFile.writeText("70021\tany\n")
        val w = WorkerProcess()
        assertEquals(RunOutcome.RETRY, w.run())
        assertTrue("nothing asked of the archive: ${archive.requests.map { it.path }}", archive.requests.isEmpty())
        assertEquals(listOf("70021"), w.queue.queued.value)
    }

    @Test fun aRecordingTheKeptListingSaysIsUnlistedIsDroppedAndNothingIsFetched() {
        FileListingStore(listingFile, "b1").write(Listing(setOf("70021"), setOf("70021")))
        queueFile.writeText("70021\tany\n")
        val w = WorkerProcess()
        w.run()
        assertTrue("nothing asked of the archive: ${archive.requests.map { it.path }}", archive.requests.isEmpty())
        runBlocking { withTimeout(5_000) { w.queue.queued.first { it.isEmpty() } } }
    }

    @Test fun aRecordingTheKeptListingListsIsDownloaded() {
        FileListingStore(listingFile, "b1").write(Listing(setOf("70021")))
        queueFile.writeText("70021\tany\n")
        val w = WorkerProcess()
        assertEquals(RunOutcome.DONE, w.run())
        assertEquals(listOf("/a.mp3", "/b.mp3"), archive.requests.map { it.path })
    }

    @Test fun aListingKeptByAnotherBuildIsNotUsed() {
        FileListingStore(listingFile, "b0").write(Listing(setOf("70021")))
        queueFile.writeText("70021\tany\n")
        val w = WorkerProcess(build = "b1")
        assertEquals(RunOutcome.RETRY, w.run())
        assertTrue(archive.requests.isEmpty())
        assertEquals(listOf("70021"), w.queue.queued.value)
    }

    @Test fun inTheAppsProcessNoWordInTimeIsNotAPassThrough() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val recordings = RecordingLibrary(
            scope = scope,
            shelfStore = InMemoryShelfStore(Shelf(listOf(StoredRecording(r, addedAt = 1)))),
            places = FilePositionStores(File(tmp.root, "places"), Dispatchers.IO, scope, report = {}),
            packs = PackSource { null },
            bundled = { BookState.NoBook },
            // The shelf makes an engine for every recording; this one is never run.
            downloadsFor = { _, _ ->
                object : io.github.andrepaim.libretto.data.Downloads {
                    override val state = kotlinx.coroutines.flow.MutableStateFlow<io.github.andrepaim.libretto.data.DownloadState>(io.github.andrepaim.libretto.data.DownloadState.NotDownloaded)
                    override val onPhone = kotlinx.coroutines.flow.MutableStateFlow<List<libretto.core.LocalFile?>>(emptyList())
                    override fun start(files: List<io.github.andrepaim.libretto.data.AudioFile>) = Unit
                }
            },
            judgeWaitMs = 100,
        )
        recordings.judging = true
        try {
            recordings.downloadsOf("70021")
            fail("an unjudged recording was let through")
        } catch (e: NotYet) {
            // stays queued
        }
    }

    @Test fun theKeptListingIsReadBackOnlyWhole() {
        val store = FileListingStore(listingFile, "b1")
        assertNull(store.read())
        store.write(Listing(setOf("1", "2"), setOf("2")))
        assertEquals(Listing(setOf("1", "2"), setOf("2")), store.read())
        assertEquals("libretto_listing\t1\nbuild\tb1\nlisted\t1\nunlisted\t2\n", listingFile.readText())
        listingFile.appendText("maybe\t3\n")
        assertNull("a line of another kind", store.read())
    }
}
