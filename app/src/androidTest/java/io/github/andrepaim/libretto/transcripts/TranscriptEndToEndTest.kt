package io.github.andrepaim.libretto.transcripts

import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.LibrettoApplication
import io.github.andrepaim.libretto.MainActivity
import io.github.andrepaim.libretto.TestContainers
import io.github.andrepaim.libretto.catalog.BundledCatalogs
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.FileSettings
import io.github.andrepaim.libretto.data.ThemeChoice
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.playback.LocalArchive
import io.github.andrepaim.libretto.playback.PlaybackHub
import io.github.andrepaim.libretto.playback.ServicePlayer
import io.github.andrepaim.libretto.recordings.FilePositionStores
import io.github.andrepaim.libretto.recordings.FileShelfStore
import io.github.andrepaim.libretto.recordings.PackSource
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.ui.transcript.LitPhrase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import libretto.core.catalog.CatalogKeeper
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.TranscriptJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream

/**
 * Transcripts end to end with the real recogniser, the real queue, the real foreground service
 * and the real player: the shared catalog fixture's recording 2 (two parts, audio only), whose
 * parts are whisper.cpp's public-domain sample (jfk.mp3, 11 s) and the same frames repeated
 * (443 s), served by a stand-in for the Internet Archive on the device's loopback interface. The
 * tiny model is taken in from a file pushed beforehand (skipped without it):
 *
 *     adb -s emulator-5584 push /path/to/data/models/ggml-tiny.bin /data/local/tmp/libretto-speech/ggml-tiny.bin
 *
 * [aMadeTranscriptFollowsTheVoice] finds the book, downloads it, presses Make transcript (the
 * sheet, Tiny), reads the text as it is made, sees the lit phrase follow playback and a tap move
 * the audio, and returns while the second part is still being recognised. Run on its own, then
 * kill the app, then run [theTranscriptGoesOnAfterTheAppWasKilled]:
 *
 *     am instrument -w -e class io.github.andrepaim.libretto.transcripts.TranscriptEndToEndTest#aMadeTranscriptFollowsTheVoice …
 *     am force-stop io.github.andrepaim.libretto.debug
 *     am instrument -w -e class io.github.andrepaim.libretto.transcripts.TranscriptEndToEndTest#theTranscriptGoesOnAfterTheAppWasKilled …
 *
 * Everything lives in `files/transcript-e2e/`, kept between the two and deleted at the end of the second.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TranscriptEndToEndTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val wait = 120_000L
    private val app = ApplicationProvider.getApplicationContext<LibrettoApplication>()
    private val dir = File(app.filesDir, "transcript-e2e")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var archive: LocalArchive
    private lateinit var transcripts: AppTranscripts
    private val modelFile = File(InstrumentationRegistry.getArguments().getString("speechModel") ?: "/data/local/tmp/libretto-speech/ggml-tiny.bin")

    private val bundled = object : BundledCatalogs {
        private val assets = InstrumentationRegistry.getInstrumentation().context.assets
        override fun open(name: String): InputStream? = when (name) {
            BundledCatalogs.PREPARED -> assets.open("prepared/catalog.json")
            BundledCatalogs.ALL -> assets.open("one-file/catalog.json")
            else -> null
        }
    }

    private fun asset(name: String): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    /** The app's whole wiring over the test's own folder, the stand-in archive and its model address. */
    private fun install(): DefaultAppContainer {
        archive = LocalArchive()
        val source = BookSource.once(TestContainers.tinyPack, Dispatchers.IO)
        val network = MutableStateFlow<NetworkAccess?>(NetworkAccess(blocked = false, metered = false))
        val store = AudioStore(File(dir, "audio"))
        val transfer = FileTransfer(LibrettoHttp.client("test"))
        val answers = MobileDataAnswers(File(dir, "answers.properties"))
        val report: (String) -> Unit = { Log.w(TAG, it) }
        val recordings = RecordingLibrary(
            scope = scope,
            shelfStore = FileShelfStore(File(dir, "library/shelf.json"), Dispatchers.IO, scope, report),
            places = FilePositionStores(File(dir, "places"), Dispatchers.IO, scope, report),
            packs = PackSource.bundled { source.load() },
            bundled = { source.load() },
            downloadsFor = { _, s -> AudioDownloads(s, store, transfer, { network.value }, answers, io, networkChanges = network) },
        )
        val settings = FileSettings(File(dir, "settings.properties"), Dispatchers.IO, scope)
        transcripts = AppTranscripts(app, dir, recordings, settings, modelAddress = archive.url("/models/"))
        AppTranscripts.install(transcripts)
        val container = DefaultAppContainer(
            recordings, scope, ServicePlayer(app), settings = settings,
            catalog = DefaultAppContainer.catalogOnPhone(CatalogKeeper(File(dir, "catalog")), bundled, archive = archive.url("/download/")),
            library = DefaultAppContainer.SHELF,
            transcripts = { _, _ -> transcripts.queue },
            speech = { _, _ -> transcripts.work },
            front = { transcripts.appInFront(app) },
        )
        app.container = container
        TestContainers.grantNotifications()
        return container
    }

    @After fun tearDown() {
        scope.cancel()
        io.cancel()
        if (::archive.isInitialized) archive.close()
    }

    private fun part(index: Int): PartTranscript? = File(dir, "transcripts/2/${TranscriptStore.name(index)}").takeIf { it.isFile }
        ?.let { (TranscriptJson.decode(it.readText()) as? TranscriptJson.Decoded.Ok)?.transcript }

    private fun waitForTag(tag: String, ms: Long = wait) = compose.waitUntilAtLeastOneExists(hasTestTag(tag), ms)
    private fun waitFor(text: String, ms: Long = wait) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), ms)
    /** With `-e screenshots <name>`, a screenshot to the app's external files folder, `screens/<name>-<screen>.png`. */
    private fun shoot(screen: String) {
        val name = InstrumentationRegistry.getArguments().getString("screenshots") ?: return
        compose.waitForIdle()
        Thread.sleep(800)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }
        File(folder, "$name-$screen.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun words(s: String) = s.lowercase().replace(Regex("[^a-z ]"), " ").split(' ').filter { it.isNotEmpty() }

    /**
     * Starts of the service that come while it stops (the notification's Cancel, sent here from
     * another thread again and again, with nothing to make) never hold the main thread: each post
     * to it runs within a second, and the service ends stopped (issue #76). Needs no model.
     */
    @Test fun startsThatComeAsTheServiceStopsLeaveTheMainThreadFree() {
        dir.deleteRecursively()
        install()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("home")
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val cancel = android.content.Intent(app, TranscriptService::class.java).setAction(TranscriptService.ACTION_CANCEL)
            var slowest = 0L
            repeat(150) { i ->
                app.startForegroundService(cancel)
                Thread.sleep((i % 7).toLong())
                val ran = java.util.concurrent.CountDownLatch(1)
                val t0 = System.nanoTime()
                main.post { ran.countDown() }
                assertTrue("the main thread was held at start $i", ran.await(5, java.util.concurrent.TimeUnit.SECONDS))
                slowest = maxOf(slowest, (System.nanoTime() - t0) / 1_000_000)
            }
            Log.i(TAG, "150 starts as the service stops: the slowest post to the main thread ran after $slowest ms")
            assertTrue("slowest $slowest ms", slowest < 1_000)
            compose.waitUntil(wait) { !transcripts.work.isServing }
        }
        dir.deleteRecursively()
    }

    @Test fun aMadeTranscriptFollowsTheVoice() {
        assumeTrue("the tiny model is not at $modelFile (see the class comment)", modelFile.canRead())
        dir.deleteRecursively()
        val container = install()
        val jfk = asset("jfk.mp3")
        archive.put("/download/item2_librivox/file_01_64kb.mp3", jfk)
        archive.put("/download/item2_librivox/file_02_64kb.mp3", repeatFrames(jfk, 40))
        // The model, as the emulator gets it: from a file, checked like a download. Nothing is fetched.
        runBlocking { transcripts.models.takeIn(SpeechModel.TINY, modelFile) }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("home")
            compose.onNodeWithTag("nav-Search").performClick()
            waitForTag("search-field")
            compose.onNodeWithTag("search-field").performTextInput("ivan crocodile")
            waitForTag("result-work:2")
            compose.onNodeWithTag("result-work:2").performClick()
            waitForTag("work")
            // Download, then Make transcript: the sheet, Tiny (on this phone), go.
            compose.waitUntilAtLeastOneExists(hasText("Download"), wait)
            compose.onNode(hasText("Download")).performScrollTo().performClick()
            waitFor("On this phone")
            compose.onNodeWithTag("transcript-MAKE", useUnmergedTree = true).performScrollTo().performClick()
            waitForTag("make-sheet")
            shoot("make-sheet")
            compose.onNodeWithTag("model-tiny").performClick()
            compose.onNodeWithTag("make-go").performScrollTo().performClick()
            // Part 1 is made first; its text is on the phone within a minute.
            compose.waitUntil(wait) { part(0)?.complete == true }
            val p0 = part(0)!!
            val heard = words(p0.phrases.joinToString(" ") { it.text }).joinToString(" ")
            Log.i(TAG, "part 1: ${p0.phrases}")
            assertTrue(heard, "ask not what your country can do for you" in heard)
            assertTrue("no tags kept: ${p0.phrases}", p0.phrases.none { '[' in it.text })
            // Play, the player's Transcript, and the page.
            compose.onNodeWithTag("work-primary").performScrollTo().performClick()
            waitForTag("player")
            waitForTag("player-transcript")
            shoot("player")
            compose.onNodeWithTag("player-transcript").performScrollTo().performClick()
            waitForTag("transcript")
            waitForTag("para-0-0")
            compose.waitUntilAtLeastOneExists(hasText("country", substring = true), wait)
            // The lit phrase follows playback.
            val seen = HashSet<Int>()
            compose.waitUntil(wait) {
                val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(LitPhrase)).fetchSemanticsNodes()
                nodes.forEach { n -> seen += n.config[LitPhrase] }
                seen.size >= 2
            }
            Log.i(TAG, "lit phrases seen while playing: $seen")
            // A tap on a phrase moves the audio to it.
            container.player.pause()
            val target = p0.phrases.first().startMs
            compose.onNodeWithTag("para-0-0").performClick()
            compose.waitUntil(wait) { PlaybackHub.shared.state.value.let { s -> s.fileIndex == 0 && s.positionMs in (target - 300)..(target + 2_500) } }
            // Part 2's text appears as it is made, while the page shows it being made.
            waitForTag("gap-1")
            compose.waitUntil(wait) { (part(1)?.throughMs ?: 0) >= 30_000 }
            waitForTag("para-1-0")
            shoot("transcript-light")
            container.settings.setTheme(ThemeChoice.DARK)
            shoot("transcript-dark")
            container.settings.setTheme(ThemeChoice.SYSTEM)
            val p1 = part(1)!!
            Log.i(TAG, "part 2 so far: through ${p1.throughMs} ms, ${p1.phrases.size} phrases")
            assertFalse("part 2 is still being made when this test ends (the kill comes next)", p1.complete)
        }
    }

    @Test fun theTranscriptGoesOnAfterTheAppWasKilled() {
        val before = part(1)
        assumeTrue("run aMadeTranscriptFollowsTheVoice first, then kill the app", before != null && !before.complete && modelFile.canRead())
        val through = before!!.throughMs
        Log.i(TAG, "after the kill: part 2 kept through $through ms, ${before.phrases.size} phrases")
        install()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("home")
            // Nothing is pressed: the queue read back goes on from its last window.
            compose.waitUntil(240_000) { part(1)?.complete == true }
            val after = part(1)!!
            assertTrue(after.phrases.size > before.phrases.size)
            // The phrases kept before the kill are the first phrases now: nothing was heard twice.
            assertEquals(before.phrases, after.phrases.take(before.phrases.size))
            val countries = words(after.phrases.joinToString(" ") { it.text }).count { it == "country" }
            Log.i(TAG, "part 2 done: ${after.durationMs} ms, ${after.phrases.size} phrases, 'country' $countries times of 80")
            assertTrue("'country' $countries times of 80", countries in 74..80)
        }
        dir.deleteRecursively()
    }

    /** As SpeechDeviceTest: the MPEG frames of [mp3] written [times] over, a longer MP3 of the same speech. */
    private fun repeatFrames(mp3: ByteArray, times: Int): ByteArray {
        fun u(i: Int) = mp3[i].toInt() and 0xff
        var i = if (String(mp3, 0, 3, Charsets.US_ASCII) == "ID3") {
            10 + ((u(6) and 0x7f) shl 21 or ((u(7) and 0x7f) shl 14) or ((u(8) and 0x7f) shl 7) or (u(9) and 0x7f))
        } else 0
        val frames = mutableListOf<ByteArray>()
        val mpeg1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        val mpeg2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        val rates = mapOf(3 to intArrayOf(44_100, 48_000, 32_000), 2 to intArrayOf(22_050, 24_000, 16_000), 0 to intArrayOf(11_025, 12_000, 8_000))
        while (i + 4 <= mp3.size) {
            val version = (u(i + 1) shr 3) and 3
            val bitrate = (u(i + 2) shr 4) and 15
            val rate = (u(i + 2) shr 2) and 3
            if (u(i) != 0xff || (u(i + 1) and 0xe0) != 0xe0 || ((u(i + 1) shr 1) and 3) != 1 || version == 1 || bitrate == 0 || bitrate == 15 || rate == 3) {
                i++
                continue
            }
            val kbps = (if (version == 3) mpeg1 else mpeg2)[bitrate]
            val length = (if (version == 3) 144_000 else 72_000) * kbps / rates.getValue(version)[rate] + ((u(i + 2) shr 1) and 1)
            frames += mp3.copyOfRange(i, minOf(i + length, mp3.size))
            i += length
        }
        val head = String(frames.first(), 0, minOf(64, frames.first().size), Charsets.ISO_8859_1)
        val body = if ("Xing" in head || "Info" in head) frames.drop(1) else frames
        val out = java.io.ByteArrayOutputStream()
        repeat(times) { body.forEach(out::write) }
        return out.toByteArray()
    }

    private companion object {
        const val TAG = "LibrettoTranscriptE2E"
    }
}
