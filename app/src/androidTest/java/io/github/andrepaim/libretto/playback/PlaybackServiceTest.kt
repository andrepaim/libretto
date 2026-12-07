package io.github.andrepaim.libretto.playback

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.andrepaim.libretto.MainActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.sin

/**
 * The real service on a device: two generated tones of 3 s as the recording, loaded through the
 * app's ServicePlayer, seeking across the boundary both ways while paused, then playing.
 * Each step waits for the save moment the service emits, which proves the service did it.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val hub = PlaybackHub.shared
    private var player: ServicePlayer? = null

    @After fun tearDown() {
        player?.pause()
        player?.release()
        scope.cancel()
    }

    @Test fun loadsTwoFilesSeeksAcrossTheBoundaryAndPlays() = runBlocking {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val first = File(dir, "first.wav").also { writeTone(it, 3_000, 440.0) }
        val second = File(dir, "second.wav").also { writeTone(it, 3_000, 660.0) }
        val recording = Recording(
            id = "test",
            title = "Two Tones",
            author = "Nobody",
            files = listOf(
                RecordingFile(first.path, "Part 1", "1".repeat(40), 3_000, linked = false, skips = emptyList()),
                RecordingFile(second.path, "Part 2", "2".repeat(40), 3_000, linked = false, skips = emptyList()),
            ),
        )
        val saves = Channel<SavePoint>(Channel.UNLIMITED)
        scope.launch { hub.saves.collect { saves.send(it) } }
        suspend fun saved(reason: SaveReason, file: Int, ms: Long): SavePoint = withTimeout(90_000) {
            while (true) {
                val s = saves.receive()
                if (s.reason == reason && s.place.file == file && s.place.ms == ms) return@withTimeout s
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

        val p = ServicePlayer(context, { recording }).also { player = it }
        p.load(recording, null)

        // An exact seek inside the first file.
        p.seekTo(0, 2_000)
        saved(SaveReason.SEEK, 0, 2_000)
        assertEquals(0, hub.state.value.fileIndex)
        assertEquals(2_000L, hub.state.value.positionMs)
        assertEquals(listOf(3_000L, 3_000L), hub.state.value.fileDurationsMs)

        // Forward across the boundary: 2.0 s + 1.5 s is 0.5 s into the second file.
        p.seekBy(1_500)
        saved(SaveReason.SEEK, 1, 500)
        assertEquals(1, hub.state.value.fileIndex)
        assertEquals(500L, hub.state.value.positionMs)

        // Back across it: 0.5 s − 1.0 s is 2.5 s into the first file.
        p.seekBy(-1_000)
        saved(SaveReason.SEEK, 0, 2_500)
        assertEquals(0, hub.state.value.fileIndex)
        assertEquals(2_500L, hub.state.value.positionMs)

        // Play: the state says playing, and the position moves on, into the second file. Android 15
        // gives audio focus only to an app the person can see ("blocked by hardening" otherwise),
        // so the app's activity is opened first, as it is when someone presses Play.
        // The activity runs on a container with no book, so it loads nothing into the service.
        io.github.andrepaim.libretto.TestContainers.install(io.github.andrepaim.libretto.TestContainers.noPack)
        val activity = ActivityScenario.launch(MainActivity::class.java)
        p.play()
        withTimeout(90_000) {
            while (!(hub.state.value.isPlaying && hub.state.value.fileIndex == 1)) delay(50)
        }
        val reached = hub.state.value
        assertTrue("playing in the second file: $reached", reached.isPlaying && reached.fileIndex == 1)
        p.pause()
        withTimeout(30_000) {
            while (true) {
                val s = saves.receive()
                if (s.reason == SaveReason.PAUSE) break
            }
        }
        assertEquals(false, hub.state.value.isPlaying)
        activity.close()
    }

    /**
     * A part not on the phone yet is never opened: alpha 1 handed the player its placeholder at
     * start, and the player logged a "Playback error" for a file it could not find. The person
     * sees the same either way: the part needs downloading, and nothing plays.
     */
    /**
     * Opening another recording (alpha 3's library): the player is loaded with the other one at its
     * own place, paused; the playlist, and so the notification and the lock screen, are the other
     * recording's, and the first one's pause saved its place under its own id.
     */
    @Test fun loadingAnotherRecordingReplacesThePlaylistAndItsLabels() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val a = File(dir, "a.wav").also { writeTone(it, 3_000, 440.0) }
        val b = File(dir, "b.wav").also { writeTone(it, 3_000, 550.0) }
        val c = File(dir, "c.wav").also { writeTone(it, 3_000, 660.0) }
        fun rec(id: String, title: String, files: List<File>) = Recording(
            id, title, "Nobody",
            files.mapIndexed { i, f -> RecordingFile(f.path, "Part ${i + 1}", "${i + 1}".repeat(40), 3_000, linked = false, skips = emptyList()) },
        )
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        val saves = mutableListOf<SavePoint>()
        val collecting = scope.launch { ownHub.saves.collect { saves += it } }
        try {
            director.load(rec("first", "First Book", listOf(a)), FilePoint(0, 0))
            director.play()
            withTimeout(30_000) { while (!exo.isPlaying) delay(50) }
            delay(500)
            director.load(rec("second", "Second Book", listOf(b, c)), FilePoint(1, 1_000))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertEquals(false, exo.playWhenReady)
            assertEquals(2, exo.mediaItemCount)
            assertEquals("second/1", exo.currentMediaItem?.mediaId)
            assertEquals("Second Book", exo.mediaMetadata.title?.toString())
            assertTrue(exo.currentPosition in 900L..1_100L)
            assertTrue("the first recording's place was saved under its own id", saves.any { it.place.recording == "first" && it.reason == SaveReason.PAUSE })
        } finally {
            collecting.cancel()
            director.release()
            exo.release()
        }
    }

    /**
     * Issue #53: a headset's Play after the process died starts where the app's Play would. The
     * place was saved in part 2 with other bytes than the pack's (P24): it starts again at 0.
     */
    @Test fun aHeadsetsResumptionStartsWhereTheAppsPlayWould() = runBlocking(Dispatchers.Main) {
        val saved = io.github.andrepaim.libretto.TestContainers.place(withText = false).copy(audio = libretto.core.AudioPlace("90001", 1, "0".repeat(40), 42_000))
        val container = io.github.andrepaim.libretto.TestContainers.install(
            io.github.andrepaim.libretto.TestContainers.tinyPack, position = saved, onPhone = io.github.andrepaim.libretto.TestContainers.tinyOnPhone,
        )
        val ownHub = PlaybackHub()
        ownHub.recording.value = Recording(
            "90001", "The Lantern", null,
            listOf(
                RecordingFile("/nowhere/0.mp3", "Part 1", io.github.andrepaim.libretto.TestContainers.tinyOnPhone[0].sha1, 60_000, linked = true, skips = emptyList()),
                RecordingFile("/nowhere/1.mp3", "Part 2", io.github.andrepaim.libretto.TestContainers.tinyOnPhone[1].sha1, 95_000, linked = true, skips = emptyList()),
            ),
        )
        val items = withTimeout(30_000) { PlaybackService.resumption(container, ownHub) }!!
        assertEquals(2, items.mediaItems.size)
        assertEquals(1, items.startIndex)
        assertEquals(0L, items.startPositionMs)
        assertEquals(libretto.core.Notice.FileChanged(fromText = false), container.player.notice.value)
    }

    /**
     * Issue #123: a controller's Play (as the lock screen's, the notification's or a headset's) on a
     * player that has the recording starts where the app's Play would. The place was saved 8 s into
     * part 2 with other bytes than the pack's (P24): it starts again at 0, not at 8 s.
     */
    @Test fun aControllersPlayOnALoadedPlayerStartsWhereTheAppsPlayWould() = runBlocking {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val a = File(dir, "outside-1.wav").also { writeTone(it, 10_000, 440.0) }
        val b = File(dir, "outside-2.wav").also { writeTone(it, 10_000, 660.0) }
        val onPhone = io.github.andrepaim.libretto.TestContainers.tinyOnPhone
        val saved = io.github.andrepaim.libretto.TestContainers.place(withText = false).copy(audio = libretto.core.AudioPlace("90001", 1, "0".repeat(40), 8_000))
        val container = kotlinx.coroutines.withContext(Dispatchers.Main) {
            io.github.andrepaim.libretto.TestContainers.install(io.github.andrepaim.libretto.TestContainers.tinyPack, position = saved, onPhone = onPhone)
        }
        withTimeout(30_000) { container.started.await() }
        val rec = Recording(
            "90001", "The Lantern", null,
            listOf(
                RecordingFile(a.path, "Part 1", onPhone[0].sha1, 10_000, linked = false, skips = emptyList()),
                RecordingFile(b.path, "Part 2", onPhone[1].sha1, 10_000, linked = false, skips = emptyList()),
            ),
        )
        val p = ServicePlayer(context, { rec }).also { player = it }
        p.load(rec, libretto.core.AudioPlace("90001", 1, onPhone[1].sha1, 8_000))
        withTimeout(60_000) { while (!hub.state.value.loaded || hub.state.value.fileIndex != 1 || hub.state.value.positionMs < 7_000) delay(50) }
        val token = androidx.media3.session.SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
        val future = kotlinx.coroutines.withContext(Dispatchers.Main) { androidx.media3.session.MediaController.Builder(context, token).buildAsync() }
        val controller = kotlinx.coroutines.withContext(Dispatchers.IO) { future.get() }
        try {
            kotlinx.coroutines.withContext(Dispatchers.Main) { controller.play() }
            withTimeout(30_000) { while (!hub.state.value.isPlaying) delay(50) }
            assertEquals(1, hub.state.value.fileIndex)
            assertTrue("started again at 0, not at 8 s: ${hub.state.value.positionMs}", hub.state.value.positionMs < 5_000)
            assertEquals(libretto.core.Notice.FileChanged(fromText = false), kotlinx.coroutines.withContext(Dispatchers.Main) { container.player.notice.value })
        } finally {
            kotlinx.coroutines.withContext(Dispatchers.Main) { controller.release() }
        }
    }

    /**
     * Issue #120: a changed part's file replaced at the same path by its verified download (one
     * rename, as AudioStore.promote does) is opened again: the player does not go on with the bytes
     * of the file it had open. The old file is 20 s long, its replacement 5 s.
     */
    @Test fun aFileReplacedAtTheSamePathIsOpenedAgain() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val part = File(dir, "replaced.wav").also { writeTone(it, 20_000, 440.0) }
        val next = File(dir, "replaced-next.wav").also { writeTone(it, 3_000, 660.0) }
        fun rec(sha: String, ms: Long, linked: Boolean) = Recording(
            "replaced", "Replaced", null,
            listOf(
                RecordingFile(part.path, "Part 1", "1".repeat(40), ms, linked = linked, skips = emptyList(), pathSha1 = sha),
                RecordingFile(next.path, "Part 2", "2".repeat(40), 3_000, linked = false, skips = emptyList()),
            ),
        )
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        try {
            director.load(rec("a".repeat(40), 20_000, linked = false), FilePoint(0, 1_000))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertTrue("the old file: ${exo.duration}", exo.duration in 19_000..21_000)
            val download = File(dir, "replaced.wav.part").also { writeTone(it, 5_000, 880.0) }
            java.nio.file.Files.move(download.toPath(), part.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            director.update(rec("b".repeat(40), 5_000, linked = true))
            withTimeout(30_000) {
                while (exo.playbackState != androidx.media3.common.Player.STATE_READY || exo.duration !in 4_000..6_000) delay(50)
            }
            assertEquals(0, exo.currentMediaItemIndex)
        } finally {
            director.release()
            exo.release()
        }
    }

    /** Issue #54: the open recording removed, the player lets go of it, and its own play plays nothing. */
    @Test fun unloadingLeavesNothingToPlay() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val a = File(dir, "unload.wav").also { writeTone(it, 3_000, 440.0) }
        val rec = Recording("removed", "Removed Book", "Nobody", listOf(RecordingFile(a.path, "Part 1", "1".repeat(40), 3_000, linked = false, skips = emptyList())))
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        try {
            ownHub.recording.value = rec
            director.load(rec, FilePoint(0, 1_000))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            ownHub.recording.value = null
            director.unload()
            assertEquals(0, exo.mediaItemCount)
            assertEquals(false, ownHub.state.value.loaded)
            // What the media session's play (a headset, the lock screen) asks first.
            assertEquals(false, director.readyToPlay())
            director.play()
            delay(500)
            assertEquals(false, exo.isPlaying)
        } finally {
            director.release()
            exo.release()
        }
    }

    /** Issue #54 through the real service: after unload, a controller's Play (as the lock screen's) plays nothing. */
    @Test fun afterUnloadAControllersPlayPlaysNothing() = runBlocking {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val a = File(dir, "unload-service.wav").also { writeTone(it, 3_000, 440.0) }
        val rec = Recording("removed", "Removed Book", "Nobody", listOf(RecordingFile(a.path, "Part 1", "1".repeat(40), 3_000, linked = false, skips = emptyList())))
        val p = ServicePlayer(context, { rec }).also { player = it }
        p.load(rec, null)
        withTimeout(60_000) { while (!hub.state.value.loaded || hub.state.value.fileDurationsMs.isEmpty()) delay(50) }
        p.seekTo(0, 500)
        delay(1_000)
        p.unload()
        withTimeout(30_000) { while (hub.recording.value != null || hub.state.value.loaded) delay(50) }
        val token = androidx.media3.session.SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
        val future = kotlinx.coroutines.withContext(Dispatchers.Main) { androidx.media3.session.MediaController.Builder(context, token).buildAsync() }
        val controller = kotlinx.coroutines.withContext(Dispatchers.IO) { future.get() }
        try {
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                assertEquals(0, controller.mediaItemCount)
                controller.play()
            }
            delay(1_000)
            assertEquals(false, kotlinx.coroutines.withContext(Dispatchers.Main) { controller.isPlaying })
            assertEquals(false, hub.state.value.isPlaying)
        } finally {
            kotlinx.coroutines.withContext(Dispatchers.Main) { controller.release() }
        }
    }

    @Test fun aPartNotOnThePhoneIsNotOpened() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val second = File(dir, "present.wav").also { writeTone(it, 3_000, 660.0) }
        val recording = Recording(
            id = "missing-test", title = "One Tone", author = null,
            files = listOf(
                RecordingFile(null, "Part 1", "1".repeat(40), 3_000, linked = false, skips = emptyList()),
                RecordingFile(second.path, "Part 2", "2".repeat(40), 3_000, linked = false, skips = emptyList()),
            ),
        )
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        try {
            // At start, at the part that is not there.
            director.load(recording, FilePoint(0, 0))
            delay(1_500)
            assertEquals(null, exo.playerError)
            assertEquals(PlaybackIssue.FileMissing(0), ownHub.issue.value)
            assertEquals(true, ownHub.state.value.loaded)
            // Play waits for the download.
            director.play()
            delay(500)
            assertEquals(null, exo.playerError)
            assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), ownHub.issue.value)
            assertEquals(false, ownHub.state.value.isPlaying)
            // The part that is there opens and is ready.
            director.chooseFile(1)
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertEquals(null, ownHub.issue.value)
            // And back to the one that is not: still no error, the same issue as before.
            director.chooseFile(0)
            delay(1_500)
            assertEquals(null, exo.playerError)
            assertEquals(PlaybackIssue.FileMissing(0), ownHub.issue.value)
            assertEquals(0, ownHub.state.value.fileIndex)
            // The part arrives: it opens where the player waited.
            director.update(recording.copy(files = listOf(recording.files[0].copy(path = second.path), recording.files[1])))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertEquals(null, exo.playerError)
            assertEquals(null, ownHub.issue.value)
        } finally {
            director.release()
            exo.release()
        }
    }

    /**
     * A part waited for arrives while the player is at it, with the service's own sources: the
     * player opens the part's file, not the placeholder's silence. Media3 keeps a media source
     * that says it can take the new item (replaceMediaItem), and silence said so of any item, so
     * the part played as silence of its given length: a stream found on the emulator
     * (SearchToStreamDeviceTest) played 45 minutes of silence with nothing asked of the archive.
     */
    @Test fun aPartWaitedForOpensItsFileNotThePlaceholdersSilence() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val arrived = File(dir, "arrived.wav").also { it.delete() }
        // The length given (the catalog's) is not the file's: the player's length tells which it opened.
        val recording = Recording(
            id = "arrives-test", title = "One Tone", author = null,
            files = listOf(RecordingFile(null, "Part 1", "1".repeat(40), 20_000, linked = false, skips = emptyList())),
        )
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context, PartSources.of(context)).build()
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        try {
            director.load(recording, FilePoint(0, 0))
            director.play()
            delay(500)
            assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), ownHub.issue.value)
            writeTone(arrived, 5_000, 440.0)
            director.update(recording.copy(files = listOf(recording.files[0].copy(path = arrived.path))))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertEquals(null, exo.playerError)
            assertTrue("the file's length, not the placeholder's: ${exo.duration}", exo.duration in 4_000..6_000)
        } finally {
            director.release()
            exo.release()
        }
    }

    /**
     * Playback runs on into a part that is not on the phone: the part playing is heard to its end,
     * the next one's placeholder is never opened (no error, none logged), and the player waits at
     * the start of the missing part for its download (P21, P22).
     */
    @Test fun playingOnIntoAPartNotOnThePhoneFinishesThePartAndWaits() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val first = File(dir, "first-present.wav").also { writeTone(it, 8_000, 440.0) }
        val recording = Recording(
            id = "run-on-test", title = "One Tone", author = null,
            files = listOf(
                RecordingFile(first.path, "Part 1", "1".repeat(40), 8_000, linked = false, skips = emptyList()),
                RecordingFile(null, "Part 2", "2".repeat(40), 3_000, linked = false, skips = emptyList()),
            ),
        )
        // The player as the service makes it, with its sources.
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context, PartSources.of(context)).build()
        val errors = mutableListOf<androidx.media3.common.PlaybackException>()
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { errors += error }
        })
        val ownHub = PlaybackHub()
        val director = PlaybackDirector(exo, ownHub, scope)
        try {
            // Long enough a part that the player is ready with it alone (2.5 s buffered), as with a real part.
            director.load(recording, FilePoint(0, 1_000))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            director.play()
            var heardTo = 0L
            withTimeout(90_000) {
                while (!(exo.currentMediaItemIndex == 1 || errors.isNotEmpty())) {
                    heardTo = maxOf(heardTo, exo.currentPosition)
                    delay(20)
                }
            }
            delay(1_000)
            assertEquals("errors while playing on", emptyList<androidx.media3.common.PlaybackException>(), errors)
            assertEquals(null, exo.playerError)
            assertTrue("the first part heard to near its end, not $heardTo ms", heardTo >= 7_700)
            assertEquals(1, exo.currentMediaItemIndex)
            assertEquals(PlaybackIssue.FileMissing(1, playsWhenDownloaded = true), ownHub.issue.value)
            assertEquals(false, ownHub.state.value.isPlaying)
        } finally {
            director.release()
            exo.release()
        }
    }

    /**
     * A place in the last seconds of a part whose next part is not on the phone: the player gets
     * ready there. With a placeholder that failed to open it stayed buffering, waiting for a next
     * part that never came, and Play played nothing.
     */
    @Test fun aPlaceInAPartsLastSecondsBeforeAMissingPartIsReady() = runBlocking(Dispatchers.Main) {
        val dir = File(context.cacheDir, "playback-test").apply { mkdirs() }
        val first = File(dir, "short-present.wav").also { writeTone(it, 3_000, 440.0) }
        val recording = Recording(
            id = "last-seconds-test", title = "One Tone", author = null,
            files = listOf(
                RecordingFile(first.path, "Part 1", "1".repeat(40), 3_000, linked = false, skips = emptyList()),
                RecordingFile(null, "Part 2", "2".repeat(40), 3_000, linked = false, skips = emptyList()),
            ),
        )
        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context, PartSources.of(context)).build()
        val director = PlaybackDirector(exo, PlaybackHub(), scope)
        try {
            director.load(recording, FilePoint(0, 1_000))
            withTimeout(30_000) { while (exo.playbackState != androidx.media3.common.Player.STATE_READY) delay(50) }
            assertEquals(null, exo.playerError)
        } finally {
            director.release()
            exo.release()
        }
    }

    /** A mono 16-bit PCM WAV of a sine tone, [ms] long at 22,050 Hz. */
    private fun writeTone(file: File, ms: Int, hz: Double) {
        val rate = 22_050
        val samples = rate * ms / 1000
        DataOutputStream(FileOutputStream(file).buffered()).use { out ->
            fun int(v: Int) = out.writeInt(Integer.reverseBytes(v))
            fun short(v: Int) = out.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
            out.writeBytes("RIFF"); int(36 + samples * 2); out.writeBytes("WAVE")
            out.writeBytes("fmt "); int(16); short(1); short(1); int(rate); int(rate * 2); short(2); short(16)
            out.writeBytes("data"); int(samples * 2)
            for (i in 0 until samples) short((sin(2 * PI * hz * i / rate) * 8_000).toInt())
        }
    }
}
