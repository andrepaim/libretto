package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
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
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.playback.PartSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

/**
 * The container gives the player each part streamed, waiting or on the phone as the streaming rule
 * says, and a new recording whenever the network, the person's mobile-data answer or the files on
 * the phone change. The real download against a local server (nothing reaches the network); the
 * player is a fake, so nothing is streamed here: the device tests stream (StreamingPlaybackTest).
 */
class ContainerStreamingTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main") }
    private val mainDispatcher = main.asCoroutineDispatcher()
    private val scopes = mutableListOf<CoroutineScope>()
    private val wifi = NetworkAccess(blocked = false, metered = false)
    private val mobile = NetworkAccess(blocked = false, metered = true)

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

    private fun assets() = object : PackFiles {
        val files = mapOf(
            "90001.edition-pack.json" to Fixtures.packText(),
            "recording.json" to Fixtures.recordingJson(listOf(archive.url("/a.mp3"), archive.url("/b.mp3"))),
        )
        override fun list() = files.keys.toList()
        override fun read(name: String) = files[name]
    }

    private class Rig(val container: DefaultAppContainer, val player: FakePlayer, val network: MutableStateFlow<NetworkAccess?>)

    private fun rig(network: NetworkAccess?): Rig {
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher).also { scopes += it }
        val io = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val book = BookSource.once(assets(), Dispatchers.IO)
        val changes = MutableStateFlow(network)
        val downloads = AudioDownloads(
            source = { RecordingSource.of((book.load() as? BookState.Ready)?.installed) },
            store = AudioStore(File(tmp.root, "audio")),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { changes.value },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = io,
            networkChanges = changes,
        )
        val player = FakePlayer(requireFiles = true)
        val container = runBlocking(mainDispatcher) { DefaultAppContainer(book, scope, InMemoryPositionStore(), player, downloads) }
        return Rig(container, player, changes)
    }

    private fun <T> onMain(block: () -> T): T = runBlocking(mainDispatcher) { block() }

    private fun until(what: String, condition: () -> Boolean) = runBlocking {
        kotlinx.coroutines.withTimeoutOrNull(10_000) { while (!withContext(mainDispatcher) { condition() }) delay(10) } ?: throw AssertionError("waited 10 s for: $what")
    }

    private fun Rig.plays(): List<PartPlay>? = player.recording?.files?.map { it.play }

    @Test fun onWifiThePartsNotOnThePhoneAreStreamedFromTheirAddresses() {
        val r = rig(wifi)
        until("streamed") { r.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        assertEquals(listOf(PartSource.Stream(archive.url("/a.mp3")), PartSource.Stream(archive.url("/b.mp3"))), r.player.recording!!.files.map { it.source })
        assertEquals("never linked while streamed", listOf(false, false), r.player.recording!!.files.map { it.linked })
        assertTrue("the container itself fetches nothing", archive.requests.isEmpty())
    }

    @Test fun theNetworkGoingAndComingBackIsGivenToThePlayerAsUpdates() {
        val r = rig(wifi)
        until("streamed") { r.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        val loads = r.player.updates
        r.network.value = null
        until("waits for a network") { r.plays() == listOf(PartPlay.WAITS_FOR_NETWORK, PartPlay.WAITS_FOR_NETWORK) }
        r.network.value = wifi
        until("streamed again") { r.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        assertTrue("as updates, not new loads", r.player.updates >= loads + 2)
        assertTrue(archive.requests.isEmpty())
    }

    @Test fun onMobileDataNothingStreamsUntilThePersonAllowsItForTheRecording() {
        val r = rig(mobile)
        until("waits for Wi-Fi") { r.plays() == listOf(PartPlay.WAITS_FOR_WIFI, PartPlay.WAITS_FOR_WIFI) }
        // Playing does not stream it, nor start a download over mobile data unasked.
        onMain { r.container.player.play() }
        Thread.sleep(300)
        assertEquals(listOf(PartPlay.WAITS_FOR_WIFI, PartPlay.WAITS_FOR_WIFI), r.plays())
        assertTrue(archive.requests.isEmpty())
        // The one answer per recording that downloads ask for covers streaming too.
        onMain { r.container.books.answerMobileData(true) }
        // (The part waited for then plays, and being a prepared recording's, its download starts too.)
        until("streamed, or on the phone") { r.plays()?.none { it == PartPlay.WAITS_FOR_WIFI } == true }
    }

    @Test fun withoutAnyNetworkInformationNothingStreams() {
        val r = rig(null)
        until("loaded") { r.player.recording != null }
        assertEquals(listOf(PartPlay.WAITS_FOR_NETWORK, PartPlay.WAITS_FOR_NETWORK), r.plays())
    }

    @Test fun aStreamedPartOfAPreparedRecordingIsDownloadedWhileItPlaysAndThenPlaysFromItsFile() {
        val r = rig(wifi)
        until("streamed") { r.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        assertEquals(DownloadState.NotDownloaded, onMain { r.container.books.download.value })
        // P21, confirm 13: playing a streamed part of a prepared recording downloads it, on Wi-Fi by itself.
        onMain { r.container.player.play() }
        until("downloaded") { r.container.books.download.value == DownloadState.Downloaded }
        until("from the files") { r.plays() == listOf(PartPlay.ON_PHONE, PartPlay.ON_PHONE) }
        assertEquals(listOf(true, true), r.player.recording!!.files.map { it.linked })
        assertTrue("still playing", onMain { r.player.state.value.isPlaying })
    }

    @Test fun aDownloadCancelledWhileStreamingIsNotStartedAgainByItself() {
        val r = rig(wifi)
        archive.slow += "/a.mp3"
        until("streamed") { r.plays() == listOf(PartPlay.STREAMED, PartPlay.STREAMED) }
        onMain { r.container.player.play() }
        until("downloading") { r.container.books.download.value is DownloadState.Downloading }
        onMain { r.container.books.cancelDownload() }
        until("stopped") { r.container.books.download.value !is DownloadState.Downloading }
        val asked = archive.requests.size
        // Still streaming and playing: pausing and playing again does not start it again either.
        onMain { r.container.player.pause() }
        onMain { r.container.player.play() }
        Thread.sleep(500)
        assertEquals(asked, archive.requests.size)
        assertTrue(r.container.books.download.value !is DownloadState.Downloading)
    }
}
