package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.Book
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import libretto.core.PackFit
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/** The whole recording: files in order, what the screens are told, restarts, and the mobile-data rule. */
class AudioDownloadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private lateinit var root: File
    private lateinit var dir: File
    private lateinit var answersFile: File
    private val scopes = mutableListOf<CoroutineScope>()
    private val pack = Fixtures.pack()
    private var network: NetworkAccess? = NetworkAccess(blocked = false, metered = false)

    private val book = Book(
        librivoxId = 90001, title = "Lantern", author = null, readers = emptyList(),
        files = listOf(
            AudioFile(Fixtures.NAMES[0], "Chapter 1", Fixtures.first.size.toLong(), "", 1000),
            AudioFile(Fixtures.NAMES[1], "Chapter 2", Fixtures.second.size.toLong(), "", 1000),
        ),
        readAlong = ReadAlong.READY, chapters = emptyList(),
    )

    @Before
    fun setUp() {
        archive = TestArchive()
        archive.put("/a.mp3", Fixtures.first, etag = "\"e0\"")
        archive.put("/b.mp3", Fixtures.second, etag = "\"e1\"")
        root = File(tmp.root, "audio")
        dir = File(root, "90001")
        answersFile = File(tmp.root, "download-answers.properties")
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
    }

    private fun listJson(librivoxId: String = "90001") = Fixtures.recordingJson(listOf(archive.url("/a.mp3"), archive.url("/b.mp3")), librivoxId = librivoxId)

    private fun downloads(
        source: RecordingSource = RecordingSource.Ready(pack, RecordingList.parse(listJson())),
        background: Background? = null,
    ): AudioDownloads {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return AudioDownloads(
            source = { source },
            store = AudioStore(root),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = MobileDataAnswers(answersFile),
            scope = scope,
            background = background,
        )
    }

    private fun AudioDownloads.await(predicate: (DownloadState) -> Boolean): DownloadState =
        runBlocking { withTimeout(10_000) { state.first(predicate) } }

    private fun AudioDownloads.settled(): BookDownload =
        runBlocking { withTimeoutOrNull(10_000) { detail.first { !it.checking && !it.running } } } ?: error("not settled: ${detail.value}")

    private fun paths() = archive.requests.map { it.path }

    @Test
    fun `downloads the files in order with progress, then says Downloaded`() {
        val d = downloads()
        d.settled()
        val seen = Collections.synchronizedList(mutableListOf<DownloadState>())
        val watcher = CoroutineScope(Dispatchers.IO).also { scopes += it }.launch { d.state.collect { seen += it } }
        d.start(book)
        d.await { it == DownloadState.Downloaded }
        watcher.cancel()
        assertEquals(listOf("/a.mp3", "/b.mp3"), paths())
        val running = seen.filterIsInstance<DownloadState.Downloading>()
        assertTrue("some progress was reported: $seen", running.isNotEmpty())
        assertTrue(running.all { it.fileCount == 2 && it.bytesTotal == (Fixtures.first.size + Fixtures.second.size).toLong() })
        assertTrue("files done only grows", running.zipWithNext().all { (a, b) -> b.filesDone >= a.filesDone && b.bytesDone >= a.bytesDone })
        assertArrayEquals(Fixtures.first, AudioStore(root).file(pack, 0).readBytes())
        assertArrayEquals(Fixtures.second, AudioStore(root).file(pack, 1).readBytes())
        assertEquals(listOf(FileState.VERIFIED, FileState.VERIFIED), d.detail.value.files.map { it.state })
    }

    @Test
    fun `at the next start a downloaded book is Downloaded without a single request`() {
        val first = downloads()
        first.settled()
        first.start(book)
        first.await { it == DownloadState.Downloaded }
        val before = archive.requests.size

        val next = downloads()
        assertEquals(DownloadState.Downloaded, next.await { it == DownloadState.Downloaded })
        assertEquals(before, archive.requests.size)
        assertEquals(PackFit.Verdict.FITS, next.detail.value.fit)
    }

    @Test
    fun `killed between files, the next start fetches only what is missing`() {
        archive.slow += "/b.mp3"
        val first = downloads()
        first.settled()
        first.start(book)
        runBlocking { withTimeout(10_000) { while (AudioStore(root).partial(pack, 1).length() < 2048) delay(10) } }
        scopes.forEach { it.cancel() } // the process dies; nothing is told
        runBlocking { scopes.forEach { it.coroutineContext[Job]!!.join() } }
        archive.slow.clear()
        val before = archive.requests.size

        val next = downloads()
        val after = next.settled()
        assertEquals(FileState.VERIFIED, after.files[0].state)
        assertEquals(FileState.PARTLY, after.files[1].state)
        assertTrue(next.state.value is DownloadState.NotDownloaded)
        next.start(book)
        next.await { it == DownloadState.Downloaded }
        val again = archive.requests.drop(before)
        assertEquals(listOf("/b.mp3"), again.map { it.path })
        assertTrue("the second file resumed", again.single().getHeader("Range") != null)
    }

    @Test
    fun `a pack for another recording is refused before any byte is fetched`() {
        val d = downloads(RecordingSource.Ready(pack, RecordingList.parse(listJson(librivoxId = "90002"))))
        d.settled()
        d.start(book)
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertTrue(failed.reason, failed.reason.contains("not for this recording"))
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `a build without the recording's file list says so`() {
        val d = downloads(RecordingSource.Unavailable("This build has no list of the recording's audio files."))
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertTrue(failed.reason.contains("no list"))
    }

    @Test
    fun `a part that is not the audio the text was prepared for is deleted and named, and the other parts are kept`() {
        archive.put("/b.mp3", Fixtures.bytes(9, Fixtures.second.size), etag = "\"e1\"")
        val d = downloads()
        d.settled()
        d.start(book)
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertTrue(failed.reason, failed.reason.contains("Part 2"))
        assertTrue(failed.reason, failed.reason.contains("not the audio"))
        val detail = d.detail.value
        assertEquals(listOf(FileState.VERIFIED, FileState.NOT_THE_AUDIO), detail.files.map { it.state })
        assertTrue(detail.files[1].failure is DownloadFailure.NotTheAudio)
        assertFalse(AudioStore(root).file(pack, 1).exists())
        assertEquals("what is on the phone fits; only part 1 is linked", PackFit.Verdict.FITS, detail.fit)
        assertEquals(setOf(0), detail.linked)
    }

    @Test
    fun `a missing file is named, and the next files are still fetched`() {
        val list = RecordingList.parse(Fixtures.recordingJson(listOf(archive.url("/gone.mp3"), archive.url("/b.mp3"))))
        val d = downloads(RecordingSource.Ready(pack, list))
        d.settled()
        d.start(book)
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertTrue(failed.reason, failed.reason.contains("Part 1"))
        assertEquals(listOf(FileState.FAILED, FileState.VERIFIED), d.detail.value.files.map { it.state })
    }

    @Test
    fun `a network failure stops the run and says that trying again continues`() {
        repeat(10) { archive.dropOnce += "/a.mp3" }
        val d = downloads()
        d.settled()
        d.start(book)
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertTrue(failed.reason, failed.reason.contains("connection"))
        assertFalse("the second file is not attempted", paths().contains("/b.mp3"))
        val part = d.detail.value.files[0]
        assertEquals(FileState.FAILED, part.state)
        assertTrue(part.failure is DownloadFailure.Network)
        assertTrue("its bytes so far are kept", part.bytesOnPhone > 0)
    }

    @Test
    fun `a file altered on the phone is reported at start and fetched again on the next download`() {
        val first = downloads()
        first.settled()
        first.start(book)
        first.await { it == DownloadState.Downloaded }
        val f = AudioStore(root).file(pack, 0)
        val time = f.lastModified()
        f.writeBytes(Fixtures.bytes(77, Fixtures.first.size))
        f.setLastModified(time + 5_000)

        val next = downloads()
        val detail = next.settled()
        assertEquals(FileState.CHANGED, detail.files[0].state)
        assertTrue(next.state.value !is DownloadState.Downloaded)
        next.start(book)
        next.await { it == DownloadState.Downloaded }
        assertArrayEquals(Fixtures.first, f.readBytes())
    }

    @Test
    fun `deleting the book's audio leaves nothing and says NotDownloaded`() {
        val d = downloads()
        d.settled()
        d.start(book)
        d.await { it == DownloadState.Downloaded }
        runBlocking { d.deleteAudio() }
        assertEquals(DownloadState.NotDownloaded, d.state.value)
        assertEquals(listOf(FileState.NOT_DOWNLOADED, FileState.NOT_DOWNLOADED), d.detail.value.files.map { it.state })
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `on mobile data the first download of a book asks, once, and the answer is kept`() {
        network = NetworkAccess(blocked = false, metered = true)
        val d = downloads()
        d.settled()
        d.start(book)
        assertEquals(NetworkDecision.ASK_MOBILE_DATA, d.detail.value.network)
        assertTrue(archive.requests.isEmpty())

        d.answerMobileData(allow = true)
        d.await { it == DownloadState.Downloaded }
        assertEquals(MobileDataAnswer.ALLOWED, MobileDataAnswers(answersFile)["90001"])

        runBlocking { d.deleteAudio() }
        val again = downloads()
        again.settled()
        again.start(book)
        again.await { it == DownloadState.Downloaded }
        assertEquals(null, again.detail.value.network)
    }

    @Test
    fun `declining mobile data waits for Wi-Fi, through the background runner`() {
        network = NetworkAccess(blocked = false, metered = true)
        val runner = RecordingBackground()
        val d = downloads(background = runner)
        d.settled()
        d.start(book)
        d.answerMobileData(allow = false)
        assertEquals(NetworkDecision.WAIT_FOR_WIFI, d.detail.value.network)
        assertEquals(listOf(true), runner.scheduled)
        assertEquals(MobileDataAnswer.DECLINED, MobileDataAnswers(answersFile)["90001"])
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `on Wi-Fi, not yet asked about mobile data, the background runner is held to unmetered networks, and pause cancels it`() {
        val runner = RecordingBackground()
        val d = downloads(background = runner)
        d.settled()
        d.start(book)
        assertEquals("mobile data is not used before the person allows it", listOf(true), runner.scheduled)
        assertTrue(d.detail.value.queued)
        d.pause()
        assertEquals(1, runner.cancelled)
        assertFalse(d.detail.value.queued)
        // The worker calls run(): it does the work in that process.
        runBlocking { d.run() }
        assertEquals(DownloadState.Downloaded, d.state.value)
    }

    @Test
    fun `after a restart, work the background runner still holds shows as under way`() {
        val runner = RecordingBackground()
        runner.pending.value = true // WorkManager kept the request across the restart, waiting for Wi-Fi
        val d = downloads(background = runner)
        d.settled()
        assertTrue(runBlocking { withTimeout(10_000) { d.detail.first { it.queued } }.queued })
        assertTrue(d.state.value is DownloadState.Downloading)
        d.start(book)
        assertTrue("already arranged: not scheduled again", runner.scheduled.isEmpty())
        runner.pending.value = false
        runBlocking { withTimeout(10_000) { d.detail.first { !it.queued } } }
        assertEquals(DownloadState.NotDownloaded, d.state.value)
    }

    @Test
    fun `a worker started in a fresh process does not download for a refused pack, however soon it runs`() {
        repeat(20) {
            val d = downloads(RecordingSource.Ready(pack, RecordingList.parse(listJson(librivoxId = "90002"))))
            assertEquals(RunOutcome.FAILED, runBlocking { d.run() })
        }
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `the network rule`() {
        val wifi = NetworkAccess(blocked = false, metered = false)
        val mobile = NetworkAccess(blocked = false, metered = true)
        assertEquals(NetworkDecision.GO, NetworkRule.decide(wifi, MobileDataAnswer.UNASKED))
        assertEquals(NetworkDecision.GO, NetworkRule.decide(wifi, MobileDataAnswer.DECLINED))
        assertEquals(NetworkDecision.ASK_MOBILE_DATA, NetworkRule.decide(mobile, MobileDataAnswer.UNASKED))
        assertEquals(NetworkDecision.GO, NetworkRule.decide(mobile, MobileDataAnswer.ALLOWED))
        assertEquals(NetworkDecision.WAIT_FOR_WIFI, NetworkRule.decide(mobile, MobileDataAnswer.DECLINED))
        assertEquals(NetworkDecision.WAIT_FOR_NETWORK, NetworkRule.decide(null, MobileDataAnswer.ALLOWED))
        assertEquals(NetworkDecision.WAIT_FOR_NETWORK, NetworkRule.decide(NetworkAccess(blocked = true, metered = false), MobileDataAnswer.ALLOWED))
    }

    @Test
    fun `stored answers survive a damaged file`() {
        answersFile.writeText("\u0000\u0001 not properties at all =\n90001=MAYBE\n")
        assertEquals(MobileDataAnswer.UNASKED, MobileDataAnswers(answersFile)["90001"])
        MobileDataAnswers(answersFile)["90001"] = MobileDataAnswer.ALLOWED
        assertEquals(MobileDataAnswer.ALLOWED, MobileDataAnswers(answersFile)["90001"])
    }

    private class RecordingBackground : Background {
        val scheduled = mutableListOf<Boolean>()
        var cancelled = 0
        override val pending = kotlinx.coroutines.flow.MutableStateFlow(false)
        override fun schedule(unmeteredOnly: Boolean) {
            scheduled += unmeteredOnly
        }
        override fun cancel() {
            cancelled++
        }
    }
}
