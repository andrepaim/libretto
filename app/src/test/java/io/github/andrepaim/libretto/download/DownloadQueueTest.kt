package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.library.PartInfo
import io.github.andrepaim.libretto.library.RecordingInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Several recordings downloading one after another, each paused, resumed and deleted on its own. */
class DownloadQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val scopes = mutableListOf<CoroutineScope>()
    private var network: NetworkAccess? = NetworkAccess(blocked = false, metered = false)

    @Before fun setUp() {
        archive = TestArchive()
        for (id in listOf("1", "2", "3")) {
            archive.put("/$id-a.mp3", Fixtures.bytes(id.toInt() * 10, 9_000))
            archive.put("/$id-b.mp3", Fixtures.bytes(id.toInt() * 10 + 1, 7_000))
        }
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
    }

    private fun info(id: String) = RecordingInfo(
        "7000$id", "Book $id", listOf("Author"), emptyList(),
        listOf(PartInfo("a.mp3", null, archive.url("/$id-a.mp3"), 1_000), PartInfo("b.mp3", null, archive.url("/$id-b.mp3"), 1_000)),
    )

    private inner class Rig {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val store = AudioStore(File(tmp.root, "audio"))
        val engines = ConcurrentHashMap<String, AudioDownloads>()
        val queue: DownloadQueue = DownloadQueue(File(tmp.root, "download-queue.txt"), scope, { network }, runner = null) { id -> engines[id] }
        fun add(id: String): AudioDownloads = AudioDownloads(
            source = { RecordingSource.of(info(id)) },
            store = store,
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = scope,
            background = queue.backgroundFor("7000$id"),
        ).also { engines["7000$id"] = it }
    }

    private fun AudioDownloads.await(predicate: (DownloadState) -> Boolean): DownloadState =
        runBlocking { withTimeout(10_000) { state.first(predicate) } }

    @Test fun severalRecordingsQueuedDownloadOneAfterAnother() {
        val r = Rig()
        val (one, two, three) = listOf("1", "2", "3").map { r.add(it) }
        listOf(one, two, three).forEach { it.await { s -> s != DownloadState.Checking } }
        one.start(emptyList())
        two.start(emptyList())
        three.start(emptyList())
        listOf(one, two, three).forEach { it.await { s -> s == DownloadState.Downloaded } }
        // In the order they were asked for, one recording at a time.
        val order = archive.requests.map { it.path!!.substringBefore('-') }.distinct()
        assertEquals(listOf("/1", "/2", "/3"), order)
        runBlocking { withTimeout(5_000) { r.queue.queued.first { it.isEmpty() } } }
        assertEquals((9_000L + 7_000) * 3, r.store.totalBytes())
    }

    @Test fun pausingOneRecordingLetsTheNextGoOn() {
        archive.slow += "/1-a.mp3"
        val r = Rig()
        val one = r.add("1")
        val two = r.add("2")
        one.await { it != DownloadState.Checking }
        two.await { it != DownloadState.Checking }
        one.start(emptyList())
        two.start(emptyList())
        runBlocking { withTimeout(10_000) { one.detail.first { it.files.firstOrNull()?.bytesOnPhone ?: 0 > 2_000 } } }
        assertTrue(two.state.value is DownloadState.Waiting)
        one.pause()
        two.await { it == DownloadState.Downloaded }
        assertTrue(one.state.value is DownloadState.Partly || one.state.value == DownloadState.NotDownloaded)
        runBlocking { withTimeout(5_000) { r.queue.queued.first { it.isEmpty() } } }
        // Resumed, it continues from its partial file.
        archive.slow.clear()
        one.start(emptyList())
        one.await { it == DownloadState.Downloaded }
        assertTrue(archive.requests.any { it.path == "/1-a.mp3" && it.getHeader("Range") != null })
    }

    @Test fun theQueueSurvivesARestart() {
        network = null
        val r = Rig()
        val one = r.add("1")
        one.await { it != DownloadState.Checking }
        one.start(emptyList())
        runBlocking { withTimeout(5_000) { r.queue.queued.first { it == listOf("70001") } } }
        scopes.forEach { it.cancel() }

        network = NetworkAccess(blocked = false, metered = false)
        val again = Rig()
        val next = again.add("1")
        // Read back from its file; run as WorkManager would after the restart.
        runBlocking { withTimeout(5_000) { again.queue.queued.first { it == listOf("70001") } } }
        runBlocking { again.queue.runAll(retry = false) }
        assertEquals(DownloadState.Downloaded, next.await { it == DownloadState.Downloaded })
    }
}
