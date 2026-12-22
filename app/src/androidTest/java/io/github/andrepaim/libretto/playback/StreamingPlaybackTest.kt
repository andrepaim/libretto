package io.github.andrepaim.libretto.playback

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Streaming with the real player, against a local server on the device's loopback interface
 * (nothing reaches the network): an MP3 made here of silent constant-bitrate frames (48 kHz,
 * 32 kbit/s, mono: 96 bytes and 24 ms a frame, so a place is exactly frame × 96 bytes), served with
 * ranges, redirects, a dropped connection, a 404, a server error, slowly, and offline. The player
 * is the service's, built with the app's sources ([PartSources.of]), driven through the
 * [PlaybackDirector] as the service drives it. The waits are generous: the emulator can be slow.
 *
 * The debug build allows plain HTTP to the loopback interface only (src/debug), for this server.
 */
@RunWith(AndroidJUnit4::class)
class StreamingPlaybackTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var archive: LocalArchive
    private var exo: ExoPlayer? = null
    private var director: PlaybackDirector? = null
    private val hub = PlaybackHub()

    @Before fun setUp() {
        archive = LocalArchive()
    }

    @After fun tearDown() {
        runBlocking(Dispatchers.Main) {
            director?.release()
            exo?.release()
        }
        archive.close()
        scope.cancel()
    }

    // The tests

    @Test fun streamsThroughTheArchivesRedirectWithTheAppsUserAgentAndItsSpeed() = onMain {
        archive.put("/storage/one.mp3", mp3(seconds = 20))
        archive.redirect["/download/item/one.mp3"] = "/storage/one.mp3"
        val d = director(recording(stream("/download/item/one.mp3", 20_000)))
        d.load(rec, FilePoint(0, 0))
        d.setSpeed(1.5f)
        d.play()
        waitFor("playing past 2 s") { player.isPlaying && player.currentPosition > 2_000 }
        assertEquals(listOf(PartPlay.STREAMED), hub.state.value.parts)
        assertTrue(hub.state.value.streaming)
        assertEquals(1.5f, hub.state.value.speed)
        assertNull(hub.issue.value)
        val asked = archive.requests.map { it.path }
        assertEquals("/download/item/one.mp3", asked.first())
        assertTrue("followed to the storage server: $asked", "/storage/one.mp3" in asked)
        for (r in archive.requests) {
            val agent = r.getHeader("User-Agent").orEmpty()
            assertTrue("the app's User-Agent, nothing personal: $agent", agent.matches(Regex("Libretto/[^ ]+ \\(Android\\)")))
        }
    }

    @Test fun aResumedPlaceInAStreamIsOneRangeRequestAtItsByte() = onMain {
        archive.put("/storage/long.mp3", mp3(seconds = 300))
        archive.redirect["/download/item/long.mp3"] = "/storage/long.mp3"
        val d = director(recording(stream("/download/item/long.mp3", 300_000)))
        // P16: the stored place, 4:00 into a part of 5:00, as after the app was killed.
        d.load(rec, FilePoint(0, 240_000))
        waitFor("ready") { player.playbackState == Player.STATE_READY }
        val ranges = archive.requests.filter { it.path == "/storage/long.mp3" }.mapNotNull { rangeStart(it) }
        assertTrue("a range request at the place's byte (960000), carried through the redirect: $ranges", ranges.any { abs(it - 960_000) <= FRAME_BYTES })
        assertTrue("the place: ${player.currentPosition}", abs(player.currentPosition - 240_000) <= FRAME_MS)
        d.play()
        waitFor("playing on from the place") { player.isPlaying && player.currentPosition > 241_000 }
    }

    @Test fun aSeekInAStreamAsksForTheByteItFallsOn() = onMain {
        archive.put("/one.mp3", mp3(seconds = 300))
        val d = director(recording(stream("/one.mp3", 300_000)))
        d.load(rec, FilePoint(0, 0))
        waitFor("ready") { player.playbackState == Player.STATE_READY }
        d.personSeek(FilePoint(0, 180_000))
        waitFor("ready at the place") { player.playbackState == Player.STATE_READY && abs(player.currentPosition - 180_000) <= FRAME_MS }
        val ranges = archive.requests.mapNotNull { rangeStart(it) }
        assertTrue("a range request at 720000: $ranges", ranges.any { abs(it - 720_000) <= FRAME_BYTES })
    }

    @Test fun aDroppedConnectionGoesOnFromWhereItBroke() = onMain {
        archive.put("/one.mp3", mp3(seconds = 30))
        // The first answer breaks after 10 s of audio; the player asks again from there.
        archive.breakAfter["/one.mp3"] = 40_000
        val d = director(recording(stream("/one.mp3", 30_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("playing past the break, at 12 s") { player.isPlaying && player.currentPosition > 12_000 }
        assertNull(hub.issue.value)
        assertTrue("asked again with a range: ${archive.requests.map { it.getHeader("Range") }}", archive.requests.drop(1).any { (rangeStart(it) ?: 0) > 0 })
    }

    @Test fun aPartTheArchiveDoesNotHavePausesThereSaysSoAndIsNotAskedAgain() = onMain {
        archive.put("/two.mp3", mp3(seconds = 5))
        val d = director(recording(stream("/gone.mp3", 5_000), stream("/two.mp3", 5_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("the issue") { hub.issue.value != null }
        assertEquals(PlaybackIssue.StreamFailed(0, 404), hub.issue.value)
        delay(3_000)
        assertEquals("not skipped to the next part", 0, player.currentMediaItemIndex)
        assertFalse(hub.state.value.isPlaying)
        assertEquals("a 404 is not asked again", 1, archive.requests.count { it.path == "/gone.mp3" })
        // Play is the retry: still not there, one more request, the same issue.
        d.play()
        waitFor("asked once more") { archive.requests.count { it.path == "/gone.mp3" } == 2 && hub.issue.value != null }
        assertEquals(PlaybackIssue.StreamFailed(0, 404), hub.issue.value)
    }

    @Test fun aServerErrorIsAskedAgainAFewTimesThenSaysSo() = onMain {
        archive.status["/busy.mp3"] = 503
        val d = director(recording(stream("/busy.mp3", 5_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("the issue") { hub.issue.value != null }
        assertEquals(PlaybackIssue.StreamFailed(0, 503), hub.issue.value)
        val asked = archive.requests.count { it.path == "/busy.mp3" }
        assertTrue("a few tries, spaced, not a loop: $asked", asked in 2..8)
    }

    @Test fun aSlowServerShowsBufferingAndPlaysOn() = onMain {
        // 3 KB a second for audio of 4 KB a second: the player keeps waiting for audio.
        archive.put("/slow.mp3", mp3(seconds = 60))
        archive.bytesPerSecond["/slow.mp3"] = 3_000
        val d = director(recording(stream("/slow.mp3", 60_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("buffering shown") { hub.state.value.buffering }
        waitFor("some of it played") { player.currentPosition > 1_000 }
        assertNull(hub.issue.value)
    }

    @Test fun aStreamThatLosesTheNetworkPausesWhenItsBufferRunsOutAndGoesOnAtTheSamePlace() = onMain {
        archive.put("/one.mp3", mp3(seconds = 60))
        // About 10 s of audio, then the connection breaks and the network is gone: the server answers nothing.
        archive.breakAfter["/one.mp3"] = 40_000
        archive.offlineAfterBreak = true
        val d = director(recording(stream("/one.mp3", 60_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("playing") { player.isPlaying }
        assertTrue(archive.offline)
        // The app is told (StreamRule: the part waits for a network).
        d.update(recording(stream("/one.mp3", 60_000), waits = PartPlay.WAITS_FOR_NETWORK))
        assertTrue("it plays on from its buffer", player.playWhenReady)
        waitFor("paused when the buffer ran out", timeoutMs = 120_000) { hub.issue.value is PlaybackIssue.StreamWaits }
        assertEquals(PlaybackIssue.StreamWaits(0, wifi = false, playsWhenBack = true), hub.issue.value)
        assertFalse(hub.state.value.isPlaying)
        val stoppedAt = player.currentPosition
        assertTrue("near where the audio ran out: $stoppedAt", stoppedAt in 8_000..11_000)
        // The network is back.
        archive.offline = false
        d.update(recording(stream("/one.mp3", 60_000)))
        waitFor("playing on", timeoutMs = 120_000) { player.isPlaying && player.currentPosition > stoppedAt + 1_000 }
        assertNull(hub.issue.value)
        assertTrue("from the same place", archive.requests.mapNotNull { rangeStart(it) }.any { abs(it - stoppedAt / FRAME_MS * FRAME_BYTES) <= 50 * FRAME_BYTES })
    }

    @Test fun movingToMobileDataThatIsNotAllowedStopsTheStreamAtOnce() = onMain {
        archive.put("/one.mp3", mp3(seconds = 60))
        archive.bytesPerSecond["/one.mp3"] = 8_000
        val d = director(recording(stream("/one.mp3", 60_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("playing past 1 s") { player.isPlaying && player.currentPosition > 1_000 }
        d.update(recording(stream("/one.mp3", 60_000), waits = PartPlay.WAITS_FOR_WIFI))
        assertFalse(player.playWhenReady)
        assertEquals(PlaybackIssue.StreamWaits(0, wifi = true, playsWhenBack = true), hub.issue.value)
        assertEquals(listOf(PartPlay.WAITS_FOR_WIFI), hub.state.value.parts)
        val at = player.currentPosition
        val asked = archive.requests.size
        delay(2_000)
        assertEquals("nothing more fetched", asked, archive.requests.size)
        // Wi-Fi again (or the person allowed mobile data): it goes on where it stopped.
        d.update(recording(stream("/one.mp3", 60_000)))
        waitFor("playing on") { player.isPlaying && player.currentPosition > at + 500 }
        assertTrue("from the same place, not the start", player.currentPosition >= at - FRAME_MS)
    }

    @Test fun aStreamedPartWhoseDownloadIsCheckedGoesOnFromItsFileWithoutAJump() = onMain {
        val bytes = mp3(seconds = 30)
        archive.put("/one.mp3", bytes)
        val file = File(context.cacheDir, "streaming-test/one.mp3").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val d = director(recording(stream("/one.mp3", 30_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("playing past 3 s") { player.isPlaying && player.currentPosition > 3_000 }
        val before = player.currentPosition
        // P22: the download is checked: the part is on the phone now.
        d.update(recording(onPhone(file.path, 30_000)))
        assertEquals(listOf(PartPlay.ON_PHONE), hub.state.value.parts)
        assertTrue("no jump back: ${player.currentPosition} after $before", player.currentPosition >= before)
        assertTrue("no jump ahead", player.currentPosition < before + 1_000)
        waitFor("playing from the file") { player.isPlaying && player.currentPosition > before + 1_000 }
        assertNull(hub.issue.value)
    }

    @Test fun theAudioDeletedWhileAnotherPartStreamsChangesNothingThatPlays() = onMain {
        archive.put("/one.mp3", mp3(seconds = 20))
        archive.put("/two.mp3", mp3(seconds = 5))
        val file = File(context.cacheDir, "streaming-test/two.mp3").apply { parentFile!!.mkdirs(); writeBytes(mp3(seconds = 5)) }
        val d = director(recording(stream("/one.mp3", 20_000), onPhone(file.path, 5_000)))
        d.load(rec, FilePoint(0, 0))
        d.play()
        waitFor("playing") { player.isPlaying && player.currentPosition > 1_000 }
        // The person deletes the recording's audio: part 2 streams from now on.
        file.delete()
        d.update(recording(stream("/one.mp3", 20_000), stream("/two.mp3", 5_000)))
        assertEquals(listOf(PartPlay.STREAMED, PartPlay.STREAMED), hub.state.value.parts)
        val at = player.currentPosition
        waitFor("still playing part 1") { player.isPlaying && player.currentPosition > at + 1_000 && player.currentMediaItemIndex == 0 }
    }

    @Test fun playbackRunsOnFromAFileIntoAStreamedPart() = onMain {
        archive.put("/two.mp3", mp3(seconds = 10))
        val file = File(context.cacheDir, "streaming-test/one.mp3").apply { parentFile!!.mkdirs(); writeBytes(mp3(seconds = 4)) }
        val d = director(recording(onPhone(file.path, 4_000), stream("/two.mp3", 10_000)))
        d.load(rec, FilePoint(0, 1_000))
        d.play()
        waitFor("playing in the streamed part") { player.isPlaying && player.currentMediaItemIndex == 1 && player.currentPosition > 1_000 }
        assertNull(hub.issue.value)
        assertEquals(PartPlay.STREAMED, hub.state.value.part)
    }

    @Test fun theSleepTimerStopsAtTheEndOfAStreamedPart() = onMain {
        archive.put("/one.mp3", mp3(seconds = 6))
        archive.put("/two.mp3", mp3(seconds = 6))
        val d = director(recording(stream("/one.mp3", 6_000), stream("/two.mp3", 6_000)))
        d.load(rec, FilePoint(0, 3_000))
        d.sleepAtEndOfChapter()
        d.play()
        waitFor("playing") { player.isPlaying }
        waitFor("stopped at the part's end", timeoutMs = 120_000) { !player.playWhenReady }
        val s = hub.state.value
        assertTrue("at the end of part 1: $s", s.bookPositionMs in 5_500L..6_500L)
    }

    /**
     * Through the playback service, as the app plays (its media session drives the notification and
     * the lock screen): a streamed recording is sought, played and paused, and each move saves the
     * place, as for a downloaded one.
     */
    @Test fun aStreamedRecordingPlaysThroughTheServiceAndItsPlaceIsSaved() = runBlocking {
        archive.put("/one.mp3", mp3(seconds = 120))
        val recording = recording(stream("/one.mp3", 120_000))
        val shared = PlaybackHub.shared
        val saves = Channel<SavePoint>(Channel.UNLIMITED)
        val collecting = scope.launch { shared.saves.collect { saves.send(it) } }
        suspend fun saved(reason: SaveReason, check: (SavePoint) -> Boolean): SavePoint = withTimeout(90_000) {
            var s: SavePoint
            do s = saves.receive() while (!(s.reason == reason && check(s)))
            s
        }
        // What the notification and the lock screen show comes from the media item: the same for a stream.
        val item = PlaybackDirector.mediaItem(recording, 0, recording.files[0])
        assertEquals(archive.url("/one.mp3"), item.localConfiguration?.uri.toString())
        assertEquals("Silence", item.mediaMetadata.title.toString())
        assertEquals(recording.id, item.mediaMetadata.artworkUri?.schemeSpecificPart)
        val p = ServicePlayer(context, { recording })
        io.github.andrepaim.libretto.TestContainers.install(io.github.andrepaim.libretto.TestContainers.noPack)
        val activity = ActivityScenario.launch(MainActivity::class.java)
        try {
            p.load(recording, null)
            p.seekTo(0, 60_000)
            saved(SaveReason.SEEK) { it.place.file == 0 && it.place.ms == 60_000L }
            p.play()
            withTimeout(90_000) { while (!(shared.state.value.isPlaying && shared.state.value.positionMs > 61_000)) delay(50) }
            assertEquals(listOf(PartPlay.STREAMED), shared.state.value.parts)
            p.pause()
            val paused = saved(SaveReason.PAUSE) { true }
            assertTrue("the place saved where it paused: ${paused.place}", paused.place.file == 0 && paused.place.ms > 61_000)
        } finally {
            p.pause()
            p.release()
            collecting.cancel()
            activity.close()
        }
    }

    // The rig

    private lateinit var rec: Recording
    private val player: ExoPlayer get() = exo!!

    private fun director(r: Recording): PlaybackDirector {
        rec = r
        val e = ExoPlayer.Builder(context, PartSources.of(context)).build().also { exo = it }
        return PlaybackDirector(e, hub, scope).also { director = it }
    }

    private fun stream(path: String, ms: Long) = RecordingFile(null, path, "0".repeat(40), ms, linked = false, skips = emptyList(), streamUrl = archive.url(path))
    private fun onPhone(path: String, ms: Long) = RecordingFile(path, path, "0".repeat(40), ms, linked = false, skips = emptyList())

    /** A recording of [files]; with [waits], the streamed ones wait for that instead (what StreamRule says when the network changes). */
    private fun recording(vararg files: RecordingFile, waits: PartPlay? = null) = Recording(
        id = "stream-test", title = "Silence", author = null,
        files = files.map { if (waits != null && it.streamUrl != null) it.copy(streamUrl = null, waits = waits) else it },
    )

    private fun onMain(block: suspend () -> Unit) = runBlocking(Dispatchers.Main) { block() }

    private suspend fun waitFor(what: String, timeoutMs: Long = 90_000, condition: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!condition()) delay(50) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("waited ${timeoutMs / 1000} s for: $what; state ${hub.state.value}, issue ${hub.issue.value}, error ${exo?.playerError?.errorCodeName}, requests ${archive.requests.map { "${it.path} ${it.getHeader("Range")}" }}")
        }
    }

    private fun rangeStart(r: RecordedRequest): Long? = r.getHeader("Range")?.let { Regex("bytes=(\\d+)-.*").matchEntire(it)?.groupValues?.get(1)?.toLong() }

    companion object {
        const val FRAME_BYTES = 96L
        const val FRAME_MS = 24L

        /**
         * An MPEG-1 Layer III file of silent frames: 48 kHz, 32 kbit/s, mono, no CRC, no padding,
         * so every frame is 96 bytes and 24 ms. All-zero side information decodes to silence.
         */
        fun mp3(seconds: Int): ByteArray {
            val frames = seconds * 1000 / FRAME_MS.toInt()
            val out = ByteArray(frames * FRAME_BYTES.toInt())
            for (f in 0 until frames) {
                val at = f * FRAME_BYTES.toInt()
                out[at] = 0xFF.toByte(); out[at + 1] = 0xFB.toByte(); out[at + 2] = 0x14; out[at + 3] = 0xC0.toByte()
            }
            return out
        }
    }
}

/**
 * A local stand-in for the Internet Archive, on the device's loopback interface: files with
 * ranges, redirects, a connection that breaks part-way once, fixed answers, a slow body, and an
 * offline switch under which every connection is closed at once.
 */
class LocalArchive : Dispatcher() {
    private val server = MockWebServer().also { it.dispatcher = this; it.start() }
    private val files = ConcurrentHashMap<String, ByteArray>()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val redirect: MutableMap<String, String> = ConcurrentHashMap()
    val status: MutableMap<String, Int> = ConcurrentHashMap()
    val bytesPerSecond: MutableMap<String, Int> = ConcurrentHashMap()
    /** Paths whose next answer stops after this many bytes of its body and closes the connection. */
    val breakAfter: MutableMap<String, Int> = ConcurrentHashMap()
    @Volatile var offline = false

    /** Goes [offline] as soon as an answer of [breakAfter] has been given, so the player's next try finds no network. */
    @Volatile var offlineAfterBreak = false

    /**
     * Asked once, where the archive is made (off the main thread): MockWebServer.url looks up the
     * loopback address's host name, which Android refuses on the main thread.
     */
    private val base = server.url("/")

    fun put(path: String, bytes: ByteArray) { files[path] = bytes }
    fun url(path: String): String = base.resolve(path)!!.toString()
    fun close() = server.shutdown()

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        if (offline) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
        val path = request.path ?: return MockResponse().setResponseCode(400)
        status[path]?.let { return MockResponse().setResponseCode(it) }
        redirect[path]?.let { return MockResponse().setResponseCode(302).setHeader("Location", url(it)) }
        val bytes = files[path] ?: return MockResponse().setResponseCode(404)
        val start = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-.*").matchEntire(it)?.groupValues?.get(1)?.toLong() } ?: 0L
        if (start >= bytes.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
        val length = bytes.size - start.toInt()
        val cut = breakAfter.remove(path)
        val sent = if (cut != null) minOf(cut, length) else length
        val response = MockResponse()
            .setHeader("Content-Type", "audio/mpeg")
            .setHeader("Accept-Ranges", "bytes")
            .setHeader("ETag", "\"${bytes.size}\"")
            .setBody(Buffer().write(bytes, start.toInt(), sent))
            // The length of the whole answer, also when it breaks part-way: the client sees the connection end too soon.
            .setHeader("Content-Length", length)
        if (start > 0) response.setResponseCode(206).setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
        if (cut != null) {
            response.setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
            if (offlineAfterBreak) offline = true
        }
        bytesPerSecond[path]?.let { response.throttleBody((it / 10).toLong(), 100, TimeUnit.MILLISECONDS) }
        return response
    }
}
