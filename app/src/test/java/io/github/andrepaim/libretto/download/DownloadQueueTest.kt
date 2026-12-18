package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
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
    @Volatile private var network: NetworkAccess? = NetworkAccess(blocked = false, metered = false)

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

    @Test fun onMobileDataARecordingThatKeepsToWifiWaitsAndTheNextAllowedGoesFirst() {
        network = NetworkAccess(blocked = false, metered = true)
        val scheduled = java.util.Collections.synchronizedList(mutableListOf<Pair<Boolean, Boolean>>())
        val runner = object : QueueRunner {
            override fun schedule(anyNetwork: Boolean, running: Boolean) { scheduled += anyNetwork to running }
            override fun cancel() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val engines = ConcurrentHashMap<String, AudioDownloads>()
        val queue = DownloadQueue(null, scope, { network }, runner) { engines[it] }
        val answers = MobileDataAnswers(File(tmp.root, "answers.properties")).apply { set("70002", MobileDataAnswer.ALLOWED) }
        for (id in listOf("1", "2")) {
            engines["7000$id"] = AudioDownloads(
                { RecordingSource.of(info(id)) }, AudioStore(File(tmp.root, "audio")), FileTransfer(LibrettoHttp.client("test"), sleep = {}),
                { network }, answers, scope, queue.backgroundFor("7000$id"),
            )
        }
        engines.values.forEach { it.await { s -> s != DownloadState.Checking } }
        // 1 was never asked about mobile data: it asks; told no, it waits for Wi-Fi. 2 may use mobile data.
        engines.getValue("70001").start(emptyList())
        engines.getValue("70001").await { it is DownloadState.AskMobileData }
        runBlocking { engines.getValue("70001").answer(false) }
        engines.getValue("70002").start(emptyList())
        runBlocking { withTimeout(5_000) { queue.queued.first { it == listOf("70001", "70002") } } }
        assertEquals(RunOutcome.DONE, runBlocking { queue.runAll(retry = true) })
        assertEquals(DownloadState.Downloaded, engines.getValue("70002").await { it == DownloadState.Downloaded })
        assertEquals(listOf("70001"), runBlocking { withTimeout(5_000) { queue.queued.first { it == listOf("70001") } } })
        assertEquals("asked again for Wi-Fi only, from inside the run", false to true, scheduled.last())
        assertTrue(archive.requests.none { it.path!!.startsWith("/1-") })
    }

    @Test fun aRecordingThatKeepsToWifiStopsWhenThePhoneMovesToMobileDataInAMixedQueue() {
        // Review round 1, area A, finding 4. 70001 was never allowed mobile data, 70002 was: the
        // runner is then held only to "connected" (any network). When Wi-Fi goes during 70001's
        // first part, its next part must not be fetched over mobile data.
        val scheduled = java.util.Collections.synchronizedList(mutableListOf<Pair<Boolean, Boolean>>())
        val runner = object : QueueRunner {
            override fun schedule(anyNetwork: Boolean, running: Boolean) { scheduled += anyNetwork to running }
            override fun cancel() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val engines = ConcurrentHashMap<String, AudioDownloads>()
        val queue = DownloadQueue(null, scope, { network }, runner) { engines[it] }
        val answers = MobileDataAnswers(File(tmp.root, "answers.properties")).apply { set("70002", MobileDataAnswer.ALLOWED) }
        for (id in listOf("1", "2")) {
            engines["7000$id"] = AudioDownloads(
                { RecordingSource.of(info(id)) }, AudioStore(File(tmp.root, "audio")), FileTransfer(LibrettoHttp.client("test"), sleep = {}),
                { network }, answers, scope, queue.backgroundFor("7000$id"),
            )
        }
        engines.values.forEach { it.await { s -> s != DownloadState.Checking } }
        engines.getValue("70001").start(emptyList())
        engines.getValue("70002").start(emptyList())
        runBlocking { withTimeout(5_000) { queue.queued.first { it == listOf("70001", "70002") } } }
        assertEquals("the runner may use any network", true, scheduled.last().first)
        // Wi-Fi goes while 70001's first part is being fetched: the phone is on mobile data.
        archive.onRequest = { n -> if (n == 1) network = NetworkAccess(blocked = false, metered = true) }
        runBlocking { queue.runAll(retry = true) }
        val paths = archive.requests.map { it.path }
        assertTrue("nothing more of 70001 over mobile data: $paths", "/1-b.mp3" !in paths)
        // 70002 went on; 70001 stays queued for Wi-Fi, and the runner is asked again for it.
        assertEquals(DownloadState.Downloaded, engines.getValue("70002").await { it == DownloadState.Downloaded })
        assertEquals(listOf("70001"), runBlocking { withTimeout(5_000) { queue.queued.first { it == listOf("70001") } } })
        assertEquals(false to true, scheduled.last())
    }

    @Test fun changingTheMobileDataAnswerWhileARecordingDownloadsKeepsItQueued() {
        // Review round 1, area A, finding 13. The answer cancels the queue item and enqueues it
        // again with its new network rule; the cancelled run must not take the new item with it.
        archive.slow += "/1-a.mp3"
        val r = Rig()
        val one = r.add("1")
        one.await { it != DownloadState.Checking }
        one.start(emptyList())
        runBlocking { withTimeout(10_000) { one.detail.first { (it.files.firstOrNull()?.bytesOnPhone ?: 0) > 2_000 } } }
        one.answerMobileData(true)
        archive.slow.clear()
        val done = runBlocking { kotlinx.coroutines.withTimeoutOrNull(10_000) { one.state.first { it == DownloadState.Downloaded } } }
        assertEquals("the download went on: ${one.state.value}, queue ${r.queue.queued.value}", DownloadState.Downloaded, done)
    }

    @Test fun aRecordingWhosePartSizesAreNotKnownStoppedPartWayIsPartlyDownloaded() {
        // Issue #58: the catalog gives no part sizes; what is on the phone still counts.
        archive.slow += "/1-a.mp3"
        val r = Rig()
        val one = r.add("1")
        one.await { it != DownloadState.Checking }
        one.start(emptyList())
        runBlocking { withTimeout(10_000) { one.detail.first { (it.files.firstOrNull()?.bytesOnPhone ?: 0) > 2_000 } } }
        one.pause()
        val stopped = one.await { it !is DownloadState.Downloading && it !is DownloadState.Waiting }
        assertTrue("stopped part-way: $stopped", stopped is DownloadState.Partly)
        assertTrue((stopped as DownloadState.Partly).bytesDone > 2_000)
    }

    @Test fun aRequestTheRunnerWasGivenIsInTheQueuesFileWhenTheProcessDies() {
        // Issue #119 (review round 2, area A, finding 6). The runner (WorkManager, which keeps its
        // work across a restart) must never have a request the queue's file does not hold: a process
        // that dies in between would leave a worker that finds nothing. The process is killed at
        // once, many times, at whatever point the request has reached.
        var lost = 0
        repeat(30) {
            val file = File(tmp.newFolder(), "download-queue.txt")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scheduled = java.util.concurrent.atomic.AtomicBoolean(false)
            val runner = object : QueueRunner {
                override fun schedule(anyNetwork: Boolean, running: Boolean) = scheduled.set(true)
                override fun cancel() = Unit
            }
            val queue = DownloadQueue(file, scope, { network }, runner) { null }
            queue.backgroundFor("70001").schedule(unmeteredOnly = false)
            scope.cancel() // the process dies
            runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.join() }
            if (scheduled.get() && (!file.isFile || "70001" !in file.readText())) lost++
        }
        assertEquals("requests the runner was given that the queue's file does not hold", 0, lost)
        // And without a kill, the runner is given it, once it is in the file.
        val file = File(tmp.newFolder(), "download-queue.txt")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val inFile = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val runner = object : QueueRunner {
            override fun schedule(anyNetwork: Boolean, running: Boolean) = inFile.set(file.takeIf { it.isFile }?.readText() ?: "")
            override fun cancel() = Unit
        }
        DownloadQueue(file, scope, { network }, runner) { null }.backgroundFor("70001").schedule(unmeteredOnly = false)
        runBlocking { withTimeout(5_000) { while (inFile.get() == null) kotlinx.coroutines.delay(5) } }
        assertEquals("70001\tany\n", inFile.get())
    }

    @Test fun aRecordingPausedWhileTheRunLooksItUpIsNotDownloaded() {
        // Review round 2, area A, finding 13. The run takes the first item, then waits for its
        // engine (in the app, up to 30 s for the catalog's word). A pause then takes the item out,
        // but nothing is running to cancel; with another recording queued, the run goes on and
        // downloads the paused one when the lookup returns.
        val lookingUp = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val engines = ConcurrentHashMap<String, AudioDownloads>()
        val queue = DownloadQueue(null, scope, { network }, runner = null) { id ->
            if (id == "70001") {
                lookingUp.complete(Unit)
                gate.await()
            }
            engines[id]
        }
        fun add(id: String) = AudioDownloads(
            source = { RecordingSource.of(info(id)) },
            store = AudioStore(File(tmp.root, "audio")),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = scope,
            background = queue.backgroundFor("7000$id"),
        ).also { engines["7000$id"] = it }
        val one = add("1")
        val two = add("2")
        listOf(one, two).forEach { it.await { s -> s != DownloadState.Checking } }
        one.start(emptyList())
        two.start(emptyList())
        runBlocking { withTimeout(5_000) { lookingUp.await() } }
        one.pause()
        gate.complete(Unit)
        two.await { it == DownloadState.Downloaded }
        runBlocking { withTimeout(5_000) { queue.queued.first { it.isEmpty() } } }
        val paths = archive.requests.map { it.path!! }
        assertTrue("the paused recording was downloaded: $paths", paths.none { it.startsWith("/1-") })
    }

    @Test fun anUnexpectedErrorForOneRecordingLeavesTheOthersQueuedAndDownloading() {
        // Code review 18 December 2026: anything but NotYet or a DownloadFailure escaped runAll,
        // the worker failed, and the app then emptied the whole queue without a word.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val engines = ConcurrentHashMap<String, AudioDownloads>()
        val queue = DownloadQueue(null, scope, { network }, runner = null) { id ->
            if (id == "70001") throw IllegalStateException("a bug looking up 70001") else engines[id]
        }
        for (id in listOf("1", "2")) {
            engines["7000$id"] = AudioDownloads(
                { RecordingSource.of(info(id)) }, AudioStore(File(tmp.root, "audio")), FileTransfer(LibrettoHttp.client("test"), sleep = {}),
                { network }, MobileDataAnswers(File(tmp.root, "answers.properties")), scope, queue.backgroundFor("7000$id"),
            )
        }
        engines.values.forEach { it.await { s -> s != DownloadState.Checking } }
        engines.getValue("70001").start(emptyList())
        engines.getValue("70002").start(emptyList())
        engines.getValue("70002").await { it == DownloadState.Downloaded }
        runBlocking { withTimeout(5_000) { queue.queued.first { it.isEmpty() } } }
    }

    @Test fun aPartWhoseAddressTheHttpClientRefusesFailsThatRecordingOnly() {
        // An address isWeb accepts but OkHttp cannot parse (a space in the host): the recording
        // says it cannot be fetched, and the next one in the queue still downloads.
        val r = Rig()
        val bad = AudioDownloads(
            source = {
                RecordingSource.of(
                    RecordingInfo("70001", "Book 1", listOf("Author"), emptyList(), listOf(PartInfo("a.mp3", null, "http://exa mple.org/a.mp3", 1_000))),
                )
            },
            store = r.store,
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = r.scope,
            background = r.queue.backgroundFor("70001"),
        ).also { r.engines["70001"] = it }
        val two = r.add("2")
        bad.await { it != DownloadState.Checking }
        two.await { it != DownloadState.Checking }
        bad.start(emptyList())
        two.start(emptyList())
        two.await { it == DownloadState.Downloaded }
        val failed = bad.await { it is DownloadState.Failed }
        assertEquals(DownloadState.Failed(io.github.andrepaim.libretto.data.DownloadProblem.ArchiveAnswered(listOf(0), 0)), failed)
        runBlocking { withTimeout(5_000) { r.queue.queued.first { it.isEmpty() } } }
    }

    @Test fun theQueueSurvivesARestart() {
        network = null
        val r = Rig()
        val one = r.add("1")
        one.await { it != DownloadState.Checking }
        one.start(emptyList())
        // The process dies once the request is in the queue's file (what a restart reads), not before.
        val file = File(tmp.root, "download-queue.txt")
        runBlocking { withTimeout(5_000) { while (!file.isFile || "70001" !in file.readText()) kotlinx.coroutines.delay(5) } }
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
