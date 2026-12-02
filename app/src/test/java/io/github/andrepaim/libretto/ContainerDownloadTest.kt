package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.Fixtures
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.RecordingSource
import io.github.andrepaim.libretto.download.TestArchive
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.playback.PlaybackIssue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import libretto.core.AudioPlace
import libretto.core.Checksums
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

/**
 * The container with the real download: core's reader, [AudioDownloads] against a local server
 * (nothing reaches the network), the real stores; only the player is a fake, at the
 * [io.github.andrepaim.libretto.playback.AudiobookPlayer] level. Everything of the container runs
 * on one thread, as on the main thread in the app.
 */
class ContainerDownloadTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main") }
    private val mainDispatcher = main.asCoroutineDispatcher()
    private val scopes = mutableListOf<CoroutineScope>()
    /** Counted on the IO thread that reads, looked at on the test's: an atomic, not a plain Int. */
    private val reads = java.util.concurrent.atomic.AtomicInteger()

    @Before fun setUp() {
        archive = TestArchive()
        archive.put("/a.mp3", Fixtures.first, etag = "\"e0\"")
        archive.put("/b.mp3", Fixtures.second, etag = "\"e1\"")
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
        main.shutdown()
    }

    /** The build's assets: the pack for the made-up bytes, and recording.json pointing at the local server. */
    private fun assets(librivoxId: String = "90001") = object : PackFiles {
        val files = mapOf(
            "90001.edition-pack.json" to Fixtures.packText(),
            "recording.json" to Fixtures.recordingJson(listOf(archive.url("/a.mp3"), archive.url("/b.mp3")), librivoxId = librivoxId),
        )
        override fun list() = files.keys.toList()
        override fun read(name: String) = files[name].also { reads.incrementAndGet() }
    }

    private class Rig(val container: DefaultAppContainer, val player: FakePlayer, val downloads: AudioDownloads, val positions: InMemoryPositionStore)

    private fun rig(files: PackFiles = assets(), position: Position? = null): Rig {
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher).also { scopes += it }
        val io = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val book = BookSource.once(files, Dispatchers.IO)
        val downloads = AudioDownloads(
            source = { RecordingSource.of((book.load() as? BookState.Ready)?.installed) },
            store = AudioStore(File(tmp.root, "audio")),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { NetworkAccess(blocked = false, metered = false) },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = io,
        )
        val player = FakePlayer(requireFiles = true)
        val positions = InMemoryPositionStore(position)
        val container = runBlocking(mainDispatcher) { DefaultAppContainer(book, scope, positions, player, downloads) }
        return Rig(container, player, downloads, positions)
    }

    private fun <T> onMain(block: () -> T): T = runBlocking(mainDispatcher) { block() }

    private fun until(what: String, condition: () -> Boolean) = runBlocking {
        kotlinx.coroutines.withTimeoutOrNull(10_000) { while (!withContext(mainDispatcher) { condition() }) delay(10) } ?: throw AssertionError("waited 10 s for: $what")
    }

    @Test fun aPartBecomesPlayableAndLinkedWhenItsDownloadVerifiesWithoutARestart() {
        val r = rig()
        until("the player has its recording") { r.player.recording != null }
        val first = r.player.recording!!
        assertEquals(listOf(null, null), first.files.map { it.path })
        assertEquals(listOf(false, false), first.files.map { it.linked })

        // Play before anything is on the phone: it waits for part 1 (P21; no streaming in this build).
        onMain { r.container.player.play() }
        assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), onMain { r.player.issue.value })
        assertFalse(onMain { r.player.state.value.isPlaying })

        onMain { r.container.books.startDownload() }
        until("downloaded") { r.container.books.download.value == DownloadState.Downloaded }
        until("the player was given both files") { r.player.recording!!.files.all { it.path != null } }
        val now = r.player.recording!!
        assertEquals(listOf(true, true), now.files.map { it.linked })
        assertEquals(File(tmp.root, "audio/90001").path, File(now.files[0].path!!).parentFile!!.path)
        assertTrue("its checked skips apply now", now.files[0].skips.isNotEmpty())
        assertTrue("given as updates, not a new load", r.player.updates >= 1)
        // The part waited for plays by itself once it is checked.
        assertTrue(onMain { r.player.state.value.isPlaying })
        assertNull(onMain { r.player.issue.value })
    }

    @Test fun atTheNextLaunchADownloadedBookIsLoadedWithItsFilesAtOnceAndNothingIsAnnounced() {
        val first = rig()
        until("loaded") { first.player.recording != null }
        onMain { first.container.books.startDownload() }
        until("downloaded") { first.container.books.download.value == DownloadState.Downloaded }
        scopes.forEach { it.cancel() }
        scopes.clear()

        val again = rig()
        until("loaded") { again.player.recording != null }
        assertEquals("the first recording the player is given has the files", listOf(true, true), again.player.recordings.first().files.map { it.path != null })
        assertEquals(DownloadState.Downloaded, onMain { again.container.books.download.value })
        assertNull(onMain { again.container.player.notice.value })
    }

    @Test fun theBundledFilesAreReadOnceForTheScreensAndTheDownload() {
        val r = rig()
        // Both readers of the bundled files are done: the download has looked at the phone (it read
        // them for its addresses), and the screens have the installed book. Neither waits for the
        // other, so the test waits for both rather than taking one for the other.
        until("settled") { r.container.books.download.value != DownloadState.Checking && r.container.books.installed.value != null }
        assertEquals("the pack and recording.json, once each", 2, reads.get())
        assertNotNull(onMain { r.container.books.installed.value })
    }

    @Test fun aPackThatDoesNotFitTheListedAudioIsRefusedBeforeAnyRequest() {
        val r = rig(assets(librivoxId = "90002"))
        until("refused") { r.container.books.download.value is DownloadState.Failed }
        val failed = onMain { r.container.books.download.value } as DownloadState.Failed
        assertTrue(failed.problem is DownloadProblem.NotForThisRecording)
        onMain { r.container.books.startDownload() }
        Thread.sleep(200)
        assertTrue(archive.requests.isEmpty())
    }

    @Test fun aPartCheckedWhileTheTextPlaceWasSetApartIsReconciledByTheRules() {
        // P28: the place was saved while nothing was linked; once part 1 is checked the newer place wins.
        val sha0 = Checksums.sha1Hex(Fixtures.first)
        val place = Position(recording = "90001", audio = AudioPlace("90001", 0, sha0, 45_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val r = rig(position = place)
        until("loaded") { r.player.recording != null }
        assertNull(onMain { r.positions.position.value?.text })
        onMain { r.container.books.startDownload() }
        until("downloaded") { r.container.books.download.value == DownloadState.Downloaded }
        until("the text place follows the audio") { r.positions.position.value?.text != null }
        assertEquals(4, onMain { r.positions.position.value?.text?.sentence })
    }
}
