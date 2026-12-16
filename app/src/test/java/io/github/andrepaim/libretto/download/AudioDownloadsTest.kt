package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.WaitReason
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
    @Volatile private var network: NetworkAccess? = NetworkAccess(blocked = false, metered = false)

    private val book = listOf(
        AudioFile(Fixtures.NAMES[0], "Chapter 1", Fixtures.first.size.toLong(), "", 1000),
        AudioFile(Fixtures.NAMES[1], "Chapter 2", Fixtures.second.size.toLong(), "", 1000),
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
        changes: kotlinx.coroutines.flow.Flow<NetworkAccess?> = kotlinx.coroutines.flow.emptyFlow(),
        settings: io.github.andrepaim.libretto.data.Settings? = null,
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
            networkChanges = changes,
            settings = settings,
        )
    }

    private fun AudioDownloads.await(predicate: (DownloadState) -> Boolean): DownloadState =
        runBlocking { withTimeout(10_000) { state.first(predicate) } }

    /**
     * The detail once the files have been looked at and nothing runs, with the state, the parts and
     * what is on the phone published for it too (they follow the detail, from another thread).
     */
    private fun AudioDownloads.settled(): BookDownload = runBlocking {
        withTimeoutOrNull(10_000) {
            while (true) {
                val d = detail.value
                if (!d.checking && !d.running && state.value == d.toState() && parts.value == d.parts && onPhone.value == d.onPhone) return@withTimeoutOrNull d
                kotlinx.coroutines.delay(5)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    } ?: error("not settled: ${detail.value}")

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
        // What the seam tells the rest of the app: each part's checksum and size, so both are linked.
        assertEquals(pack.recording.files.map { libretto.core.LocalFile(it.sha1, it.size) }, d.onPhone.value)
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
        // Some parts checked, the rest not: stopped part-way, by nothing the person must fix.
        val partly = next.state.value as DownloadState.Partly
        assertEquals(1 to 2, partly.filesDone to partly.fileCount)
        assertEquals(null, partly.problem)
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
        assertEquals(
            DownloadProblem.NotForThisRecording(listOf(PackFit.Reason.OTHER_RECORDING), "90001", "90002", 2, 2),
            failed.problem,
        )
        assertFalse("trying again cannot help", failed.problem.retryable)
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `a build without the recording's file list says so`() {
        val d = downloads(RecordingSource.Unavailable(io.github.andrepaim.libretto.data.DownloadProblem.NoList(null)))
        val failed = d.await { it is DownloadState.Failed } as DownloadState.Failed
        assertEquals(io.github.andrepaim.libretto.data.DownloadProblem.NoList(null), failed.problem)
    }

    @Test
    fun `a part that is not the audio the text was prepared for is deleted and named, and the other parts are kept`() {
        archive.put("/b.mp3", Fixtures.bytes(9, Fixtures.second.size), etag = "\"e1\"")
        val d = downloads()
        d.settled()
        d.start(book)
        // P23: part 1 is checked and plays with read-along; part 2 is not the audio, and is named.
        val partly = d.await { it is DownloadState.Partly } as DownloadState.Partly
        assertEquals(1, partly.filesDone)
        assertEquals(DownloadProblem.NotTheAudio(listOf(1), DownloadProblem.Mismatch.CHECKSUM), partly.problem)
        assertFalse(partly.problem!!.retryable)
        assertEquals(listOf(PartStatus.VERIFIED, PartStatus.NOT_THE_AUDIO), d.parts.value.map { it.status })
        assertEquals(DownloadProblem.NotTheAudio(listOf(1), DownloadProblem.Mismatch.CHECKSUM), d.parts.value[1].problem)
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
        val partly = d.await { it is DownloadState.Partly } as DownloadState.Partly
        assertEquals(DownloadProblem.ArchiveAnswered(listOf(0), 404), partly.problem)
        assertFalse("a file gone from the archive does not come back", partly.problem!!.retryable)
        assertEquals(listOf(FileState.FAILED, FileState.VERIFIED), d.detail.value.files.map { it.state })
    }

    @Test
    fun `a network failure stops the run and says that trying again continues`() {
        repeat(10) { archive.dropOnce += "/a.mp3" }
        val d = downloads()
        d.settled()
        d.start(book)
        // What arrived of part 1 is kept: stopped part-way, and trying again continues it.
        val partly = d.await { it is DownloadState.Partly } as DownloadState.Partly
        assertEquals(DownloadProblem.Connection(listOf(0)), partly.problem)
        assertTrue(partly.problem!!.retryable)
        assertTrue(partly.bytesDone > 0)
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
    fun `a changed part that plays stays on the phone when fetching its replacement fails`() {
        // Review round 1, area A, finding 2. A part whose bytes differ from the target's plays as
        // audio only (P23); a download that fails must not leave the phone without it.
        val first = downloads()
        first.settled()
        first.start(book)
        first.await { it == DownloadState.Downloaded }
        val f = AudioStore(root).file(pack, 0)
        val changed = Fixtures.bytes(77, Fixtures.first.size)
        val time = f.lastModified()
        f.writeBytes(changed)
        f.setLastModified(time + 5_000)

        val next = downloads()
        assertEquals(FileState.CHANGED, next.settled().files[0].state)
        assertEquals("it plays from the phone", f.path, next.pathOf(0))
        archive.scripted += okhttp3.mockwebserver.MockResponse().setResponseCode(404) // the archive no longer has it
        next.start(book)
        runBlocking { withTimeout(10_000) { next.detail.first { !it.running && it.failure != null } } }
        assertTrue("the part that played is still on the phone", f.isFile)
        assertArrayEquals(changed, f.readBytes())
        assertEquals(f.path, next.pathOf(0))
    }

    @Test
    fun `a part under way stops at once when the phone moves to mobile data the recording may not use`() {
        // Issue #47: the background runner may be held only to "any network"; the rule holds all the same.
        archive.slow += "/a.mp3"
        val changes = kotlinx.coroutines.flow.MutableStateFlow<NetworkAccess?>(network)
        val runner = RecordingBackground()
        val d = downloads(background = runner, changes = changes)
        d.settled()
        val run = CoroutineScope(Dispatchers.IO).also { scopes += it }.async { d.run() }
        runBlocking { withTimeout(10_000) { d.detail.first { (it.files.firstOrNull()?.bytesOnPhone ?: 0) > 2_000 } } }
        network = NetworkAccess(blocked = false, metered = true)
        changes.value = network
        assertEquals(RunOutcome.WAITING, runBlocking { withTimeout(10_000) { run.await() } })
        val asked = archive.requests.size
        assertEquals("one request, stopped", listOf("/a.mp3"), paths())
        assertTrue("what arrived is kept", AudioStore(root).partial(pack, 0).length() > 2_000)
        assertEquals(NetworkDecision.WAIT_FOR_WIFI, d.detail.value.network)
        Thread.sleep(300)
        assertEquals(asked, archive.requests.size)
    }

    @Test
    fun `run in this process, a download stops as soon as the phone moves to mobile data it may not use`() {
        // Issue #47 (the transcripts agent's note): no background runner, so no network constraint either.
        archive.slow += "/a.mp3"
        val changes = kotlinx.coroutines.flow.MutableStateFlow<NetworkAccess?>(network)
        val d = downloads(changes = changes)
        d.settled()
        d.start(book)
        runBlocking { withTimeout(10_000) { d.detail.first { (it.files.firstOrNull()?.bytesOnPhone ?: 0) > 2_000 } } }
        network = NetworkAccess(blocked = false, metered = true)
        changes.value = network
        runBlocking { withTimeout(10_000) { d.detail.first { !it.running } } }
        Thread.sleep(300)
        assertEquals("one request, stopped; the second part not asked for", listOf("/a.mp3"), paths())
        assertTrue("what arrived is kept", AudioStore(root).partial(pack, 0).length() > 2_000)
        assertFalse(AudioStore(root).file(pack, 0).exists())
    }

    @Test
    fun `a broken connection is not tried again over mobile data the recording may not use`() {
        // Issue #47: the connection breaks as the phone leaves Wi-Fi; the retry would go over mobile
        // data before any network change is reported.
        archive.dropOnce += "/a.mp3"
        archive.onRequest = { n -> if (n == 1) network = NetworkAccess(blocked = false, metered = true) }
        val d = downloads(background = RecordingBackground())
        d.settled()
        assertEquals(RunOutcome.WAITING, runBlocking { withTimeout(10_000) { d.run() } })
        assertEquals("not tried again", listOf("/a.mp3"), paths())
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

        runBlocking { d.answer(true) }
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
    fun `allowing mobile data with no download asked for, for streaming, starts none, and a later start uses it`() {
        network = NetworkAccess(blocked = false, metered = true)
        val runner = RecordingBackground()
        val d = downloads(background = runner)
        d.settled()
        runBlocking { d.answer(true) }
        assertTrue(d.detail.value.mobileAllowed)
        assertEquals(MobileDataAnswer.ALLOWED, MobileDataAnswers(answersFile)["90001"])
        assertEquals(DownloadState.NotDownloaded, d.state.value)
        assertEquals(emptyList<Boolean>(), runner.scheduled)
        // Declining, too, only records the answer.
        runBlocking { d.answer(false) }
        assertEquals(DownloadState.NotDownloaded, d.state.value)
        assertEquals(emptyList<Boolean>(), runner.scheduled)
        assertTrue(archive.requests.isEmpty())
        // The person then downloads it: the kept answer is used, without asking again.
        runBlocking { d.answer(true) }
        d.start(book)
        assertEquals(listOf(false), runner.scheduled)
    }

    @Test
    fun wifiOnlyOverridesAnExistingGrantEvenForAWorker() {
        val settings = io.github.andrepaim.libretto.fake.InMemorySettings()
        settings.setWifiOnly(true)
        assertTrue(NetworkAccess(blocked = false, metered = false, wifi = false).forDownload(true).metered)
        MobileDataAnswers(answersFile)["90001"] = MobileDataAnswer.ALLOWED
        network = NetworkAccess(blocked = false, metered = true)
        val runner = RecordingBackground()
        val d = downloads(background = runner, settings = settings)
        d.settled()
        d.start(book)
        assertEquals(listOf(true), runner.scheduled)
        assertEquals(NetworkDecision.WAIT_FOR_WIFI, d.detail.value.network)
        runBlocking { d.run() }
        assertTrue(archive.requests.isEmpty())
        network = NetworkAccess(blocked = false, metered = false)
        runBlocking { d.run() }
        assertEquals(DownloadState.Downloaded, d.state.value)
    }

    @Test
    fun `declining mobile data waits for Wi-Fi, through the background runner`() {
        network = NetworkAccess(blocked = false, metered = true)
        val runner = RecordingBackground()
        val d = downloads(background = runner)
        d.settled()
        d.start(book)
        runBlocking { d.answer(false) }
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
        assertEquals(DownloadState.Waiting(WaitReason.STARTING, 0, 2, 0, (Fixtures.first.size + Fixtures.second.size).toLong()), d.state.value)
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
    fun `until the files on the phone have been looked at the state is Checking, never NotDownloaded`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val d = AudioDownloads(
            source = { gate.await(); RecordingSource.Ready(pack, RecordingList.parse(listJson())) },
            store = AudioStore(root), transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network }, answers = MobileDataAnswers(answersFile), scope = scope,
        )
        assertEquals(DownloadState.Checking, d.state.value)
        gate.complete(Unit)
        assertEquals(DownloadState.NotDownloaded, d.await { it != DownloadState.Checking })
    }

    @Test
    fun `the mobile-data question, waiting for Wi-Fi and a blocked network reach the seam's state`() {
        network = NetworkAccess(blocked = false, metered = true)
        val runner = RecordingBackground()
        val changes = kotlinx.coroutines.flow.MutableStateFlow<NetworkAccess?>(null)
        val d = downloads(background = runner, changes = changes)
        d.settled()
        d.start(book)
        val total = (Fixtures.first.size + Fixtures.second.size).toLong()
        assertEquals(DownloadState.AskMobileData(total, 0, 2), d.state.value)
        runBlocking { d.answer(false) }
        assertEquals(DownloadState.Waiting(WaitReason.WIFI, 0, 2, 0, total), d.state.value)
        d.pause()
        assertEquals(DownloadState.NotDownloaded, d.state.value)
        // After a restart, work held by the runner on a network Android blocks waits for a network.
        runner.pending.value = true
        changes.value = NetworkAccess(blocked = true, metered = false)
        assertEquals(WaitReason.NETWORK, (d.await { it is DownloadState.Waiting && it.reason == WaitReason.NETWORK } as DownloadState.Waiting).reason)
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `asked about mobile data and then on Wi-Fi, it goes ahead without an answer`() {
        network = NetworkAccess(blocked = false, metered = true)
        val changes = kotlinx.coroutines.flow.MutableStateFlow<NetworkAccess?>(null)
        val d = downloads(changes = changes)
        d.settled()
        d.start(book)
        assertTrue(d.state.value is DownloadState.AskMobileData)
        network = NetworkAccess(blocked = false, metered = false)
        changes.value = network
        d.await { it == DownloadState.Downloaded }
        assertEquals(MobileDataAnswer.UNASKED, MobileDataAnswers(answersFile)["90001"])
    }

    @Test
    fun `each part's detail, and where its file is once it is on the phone`() {
        val d = downloads()
        d.settled()
        assertEquals(listOf(PartStatus.NOT_DOWNLOADED, PartStatus.NOT_DOWNLOADED), d.parts.value.map { it.status })
        assertEquals(null, d.pathOf(0))
        d.start(book)
        d.await { it == DownloadState.Downloaded }
        assertEquals(listOf(PartStatus.VERIFIED, PartStatus.VERIFIED), d.parts.value.map { it.status })
        assertEquals(listOf(Fixtures.first.size.toLong(), Fixtures.second.size.toLong()), d.parts.value.map { it.bytesOnPhone })
        assertEquals(AudioStore(root).file(pack, 1).path, d.pathOf(1))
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
    fun `an answer that cannot be saved does not throw, and what is in memory says what is stored`() {
        // Issue #49. The player's "Use mobile data for this book" calls this on the main thread; a
        // storage error must not escape it, and the answer used must be the one on disk.
        network = NetworkAccess(blocked = false, metered = true)
        val blocker = File(tmp.root, "not-a-folder").apply { writeText("x") }
        answersFile = File(blocker, "download-answers.properties") // its folder cannot be made: every write fails
        val d = downloads()
        d.settled()
        try {
            d.answerMobileData(allow = true)
        } catch (e: Exception) {
            throw AssertionError("the answer threw to its caller: $e", e)
        }
        assertFalse("told that it was not stored", runBlocking { d.answer(true) })
        assertFalse("not used for streaming", d.detail.value.mobileAllowed)
        assertEquals("not stored", MobileDataAnswer.UNASKED, MobileDataAnswers(answersFile)["90001"])
        // Nor for downloading: on mobile data the question is asked again.
        d.start(book)
        assertEquals(NetworkDecision.ASK_MOBILE_DATA, d.detail.value.network)
        assertTrue(archive.requests.isEmpty())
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

    @Test
    fun `a part that cannot be read at start is a problem of that recording, not a crash`() {
        // Review round 2, area A, finding 1. A finished part on the phone that the record does not
        // vouch for is read again at start; here its read fails with an I/O error. In the app the
        // engines' scope has no handler: an exception that leaves the start ends the process, and
        // the shelf makes an engine for every recording at every launch.
        AudioStore(root).file(pack, 0).apply { parentFile!!.mkdirs(); writeBytes(Fixtures.first) }
        val crashed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val told = Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> crashed.set(e) })
            .also { scopes += it }
        val d = AudioDownloads(
            source = { RecordingSource.Ready(pack, RecordingList.parse(listJson())) },
            store = AudioStore(root, hash = { throw java.io.IOException("I/O error") }, report = { told += it }),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = MobileDataAnswers(answersFile),
            scope = scope,
        )
        val deadline = System.currentTimeMillis() + 5_000
        while (crashed.get() == null && d.detail.value.checking && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals("nothing escapes to the process", null, crashed.get())
        assertFalse("the files on the phone were looked at", d.detail.value.checking)
        // Issue #114: the part counts as not on the phone (nothing plays or links it), the file stays, and the log says why.
        assertEquals(FileState.NOT_DOWNLOADED, d.detail.value.files[0].state)
        assertEquals(null, d.onPhone.value.getOrNull(0))
        assertTrue(AudioStore(root).file(pack, 0).isFile)
        assertTrue("told: $told", told.any { "could not be read" in it })
    }

    @Test
    fun `the mobile-data answer is written off the caller's thread`() {
        // Review round 2, area A, finding 15 (issue #49's fix). The coroutine starts undispatched on
        // the caller's thread with Dispatchers.IO in its context, so withContext(Dispatchers.IO) does
        // not leave that thread: the properties file is written by the caller (the main thread in the
        // app). Here the answers' lock is held elsewhere, as a slow disk would hold the write.
        val answers = MobileDataAnswers(answersFile)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val d = AudioDownloads(
            source = { RecordingSource.Ready(pack, RecordingList.parse(listJson())) },
            store = AudioStore(root),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { network },
            answers = answers,
            scope = scope,
        )
        d.settled()
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread { synchronized(answers) { held.countDown(); release.await() } }.apply { start() }
        held.await()
        val returned = java.util.concurrent.CountDownLatch(1)
        val caller = Thread({ d.answerMobileData(allow = true); returned.countDown() }, "main").apply { start() }
        try {
            assertTrue("the caller waited for the write", returned.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            release.countDown()
            holder.join()
            caller.join()
        }
        runBlocking { withTimeout(5_000) { d.detail.first { it.mobileAllowed } } }
        assertEquals(MobileDataAnswer.ALLOWED, MobileDataAnswers(answersFile)["90001"])
    }
}
