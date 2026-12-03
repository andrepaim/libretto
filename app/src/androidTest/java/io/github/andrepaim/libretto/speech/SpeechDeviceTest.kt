package io.github.andrepaim.libretto.speech

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.LibrettoHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.sqrt

/**
 * The speech bridge on a device, with the real model: whisper.cpp's 11-second public-domain
 * sample (third_party/whisper.cpp/samples/jfk.wav and jfk.mp3, assets of the tests' APK only)
 * and the tiny model, which the test takes in from a file pushed to the device beforehand (no
 * download; see app/README.md, "Speech"):
 *
 *     adb -s emulator-5584 push data/models/ggml-tiny.bin /data/local/tmp/libretto-speech/ggml-tiny.bin
 *
 * Another place can be named with `-e speechModel <path>`. Without the file the tests are skipped.
 * The emulator has no hardware acceleration here, so the waits are long.
 */
@RunWith(AndroidJUnit4::class)
class SpeechDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var model: File

    private fun asset(name: String): File {
        val out = File(context.cacheDir, "speech-test-$name")
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Before
    fun takeInTheModel() = runBlocking {
        val from = File(InstrumentationRegistry.getArguments().getString("speechModel") ?: "/data/local/tmp/libretto-speech/ggml-tiny.bin")
        val models = PhoneSpeechModels(File(context.filesDir, "speech-device-test"), FileTransfer(LibrettoHttp.client("device-test")))
        val ready = models.ready(SpeechModel.TINY)
        model = ready ?: run {
            assumeTrue("the tiny model is not at $from (see the class comment)", from.canRead())
            val t0 = System.nanoTime()
            models.takeIn(SpeechModel.TINY, from).also { Log.i(TAG, "model taken in from $from in ${(System.nanoTime() - t0) / 1_000_000} ms") }
        }
        assertTrue(models.state(SpeechModel.TINY) is SpeechModelState.Present)
    }

    private fun words(s: String) = s.lowercase().replace(Regex("[^a-z ]"), " ").split(' ').filter { it.isNotEmpty() }

    private fun checkJfk(windows: List<SpeechWindow>, startMs: Long = 0) {
        val phrases = windows.flatMap { it.phrases }
        val heard = words(phrases.joinToString(" ") { it.text }).joinToString(" ")
        Log.i(TAG, "heard: $phrases")
        assertTrue(heard, "ask not what your country can do for you" in heard)
        assertTrue(heard, "ask what you can do for your country" in heard)
        assertEquals(heard, 2, words(heard).count { it == "country" })
        assertTrue(windows.last().last)
        assertEquals(startMs, windows.first().startMs)
        windows.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        var previous = startMs
        for (p in phrases) {
            assertTrue("$p after $previous", p.startMs >= previous && p.endMs >= p.startMs)
            previous = p.endMs
        }
        assertTrue("${windows.last()}", windows.last().endMs in 10_900..11_100)
        assertTrue("${phrases.first()}", phrases.first().startMs < 2_000)
    }

    @Test
    fun theWavIsHeardWithItsTimes() = runBlocking {
        val windows = mutableListOf<SpeechWindow>()
        val progress = mutableListOf<SpeechProgress>()
        val done = Recognisers.phone().recognise(SpeechRequest(asset("jfk.wav"), model, "en"), onProgress = { synchronized(progress) { progress += it } }) { windows += it }
        Log.i(TAG, "jfk.wav, tiny, en: ${done.endMs} ms of audio in ${done.elapsedMs} ms with ${WhisperEngine().threadCount} threads")
        checkJfk(windows)
        assertEquals(1, windows.size)
        assertTrue(progress.zipWithNext().all { (a, b) -> b.doneMs >= a.doneMs })
        assertEquals(windows.last().endMs, progress.last().doneMs)
    }

    @Test
    fun theMp3IsDecodedLikeTheWav() {
        fun all(audio: SpeechAudio): FloatArray = audio.use {
            val out = ArrayList<Float>()
            val buffer = FloatArray(4_000)
            while (true) {
                val n = it.read(buffer, 0, buffer.size)
                if (n < 0) break
                for (i in 0 until n) out += buffer[i]
            }
            out.toFloatArray()
        }
        val wav = all(MediaCodecAudio.open(asset("jfk.wav"), 0))
        val mp3 = all(MediaCodecAudio.open(asset("jfk.mp3"), 0))
        Log.i(TAG, "decoded: wav ${wav.size} samples, mp3 ${mp3.size} samples")
        assertEquals(176_000.0, wav.size.toDouble(), 16.0)
        assertEquals(wav.size.toDouble(), mp3.size.toDouble(), 16_000 * 0.2)
        val lag = bestLag(wav, mp3, 0)
        Log.i(TAG, "mp3 against wav: lag ${lag.first} samples, correlation ${lag.second}")
        assertTrue("correlation ${lag.second}", lag.second > 0.9)
        assertTrue("lag ${lag.first}", kotlin.math.abs(lag.first) < 16 * 60)

        // From a place in the file: the first sample is the one at 5 s.
        val later = all(MediaCodecAudio.open(asset("jfk.mp3"), 5_000))
        val fromFive = bestLag(wav, later, 5_000 * 16)
        Log.i(TAG, "mp3 from 5 s against wav: lag ${fromFive.first} samples, correlation ${fromFive.second}")
        assertTrue("correlation ${fromFive.second}", fromFive.second > 0.9)
        assertTrue("lag ${fromFive.first}", kotlin.math.abs(fromFive.first - lag.first) < 16 * 30)
    }

    /** The shift of [b] against [a] from [offset] (within ±100 ms) where they agree best, and how well. */
    private fun bestLag(a: FloatArray, b: FloatArray, offset: Int): Pair<Int, Double> {
        var best = 0 to -1.0
        val n = minOf(b.size, a.size - offset) - 3_200
        for (lag in -1_600..1_600 step 4) {
            var ab = 0.0
            var aa = 0.0
            var bb = 0.0
            var i = 1_600
            while (i < n) {
                val x = a[offset + i + lag].toDouble()
                val y = b[i].toDouble()
                ab += x * y; aa += x * x; bb += y * y
                i += 2
            }
            val c = ab / sqrt(aa * bb)
            if (c > best.second) best = lag to c
        }
        return best
    }

    @Test
    fun theMp3IsHeardInShortWindowsWithNothingLostOrDoubled() = runBlocking {
        val windows = mutableListOf<SpeechWindow>()
        val short = SpeechWindows(firstMs = 4_000, nextMs = 4_000, minAdvanceMs = 1_000, silentOverlapMs = 500)
        val done = Recognisers.phone(short).recognise(SpeechRequest(asset("jfk.mp3"), model, "en")) { windows += it }
        Log.i(TAG, "jfk.mp3 in 4 s windows: ${done.windows} windows in ${done.elapsedMs} ms: ${windows.map { it.startMs to it.endMs }}")
        checkJfk(windows)
        assertTrue(windows.size >= 3)
    }

    @Test
    fun theLanguageIsFoundWhenNoneIsGiven() = runBlocking {
        val windows = mutableListOf<SpeechWindow>()
        val done = Recognisers.phone().recognise(SpeechRequest(asset("jfk.mp3"), model, null)) { windows += it }
        Log.i(TAG, "jfk.mp3, tiny, auto: ${done.endMs} ms of audio in ${done.elapsedMs} ms")
        checkJfk(windows)
    }

    @Test
    fun aRecognitionIsCancelledPromptly() = runBlocking {
        val progress = mutableListOf<SpeechProgress>()
        val job = async(Dispatchers.Default) {
            Recognisers.phone().recognise(SpeechRequest(asset("jfk.wav"), model, "en"), onProgress = { synchronized(progress) { progress += it } })
        }
        // Once whisper.cpp is under way (its first progress past the start).
        withTimeout(600_000) { while (synchronized(progress) { progress.none { it.doneMs > 0 } } && job.isActive) delay(50) }
        assertTrue("finished before it could be cancelled", job.isActive)
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val returned = (System.nanoTime() - t0) / 1_000_000
        // The next recognition waits for the native work to stop: the time it waits is how long stopping took.
        val t1 = System.nanoTime()
        val next = Recognisers.phone(SpeechWindows(firstMs = 1_000, nextMs = 1_000, minAdvanceMs = 500, silentOverlapMs = 0))
        val probe = asset("jfk.wav")
        val nextJob = async(Dispatchers.Default) { next.recognise(SpeechRequest(probe, model, "en", startMs = 10_900)) }
        nextJob.await()
        val stopped = (System.nanoTime() - t1) / 1_000_000
        Log.i(TAG, "cancel: the call returned in $returned ms; the next recognition (a short one) was done $stopped ms later")
        assertTrue(job.isCancelled)
        assertTrue("returned in $returned ms", returned < 2_000)
    }

    private companion object {
        const val TAG = "LibrettoSpeechTest"
    }
}
