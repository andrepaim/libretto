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
import java.util.concurrent.atomic.AtomicInteger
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
        android.media.MediaExtractor().apply {
            setDataSource(asset("jfk.mp3").path)
            Log.i(TAG, "jfk.mp3 track: ${getTrackFormat(0)}")
            release()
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
        // The same samples as from the start: no shift, and the same values.
        assertTrue("correlation ${fromFive.second}", fromFive.second > 0.999)
        assertEquals(lag.first, fromFive.first)
        assertEquals(mp3.size - 5_000 * 16, later.size)
        for (i in later.indices step 97) assertEquals(mp3[5_000 * 16 + i], later[i], 0f)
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

    /**
     * The MPEG audio frames of [mp3] (after its ID3v2 tag, without a Xing/Info header frame)
     * written [times] over into [out]: a longer MP3 of the same speech, made without an encoder.
     */
    private fun repeatFrames(mp3: ByteArray, times: Int, out: File) {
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
        out.outputStream().buffered().use { o -> repeat(times) { body.forEach(o::write) } }
    }

    /**
     * A clip of a few minutes, in the default windows (30 s, then 2 min), so window edges fall
     * inside speech: jfk.mp3's frames repeated `speechLongRepeats` times (default 16, 177 s), made
     * here in the cache, or the file named by `-e speechLongClip <path>`.
     */
    @Test
    fun aFewMinutesAreHeardAcrossWindowEdges() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val repeats = (args.getString("speechLongRepeats") ?: "16").toInt()
        val clip = File(context.cacheDir, "speech-test-long.mp3")
        val named = args.getString("speechLongClip")
        if (named != null) File(named).copyTo(clip, overwrite = true) else repeatFrames(asset("jfk.mp3").readBytes(), repeats, clip)
        val windows = mutableListOf<SpeechWindow>()
        val done = Recognisers.phone().recognise(SpeechRequest(clip, model, "en")) { windows += it }
        val phrases = windows.flatMap { it.phrases }
        val heard = words(phrases.joinToString(" ") { it.text })
        Log.i(TAG, "long clip, tiny, en: ${done.endMs} ms of audio in ${done.elapsedMs} ms (${"%.1f".format(done.endMs.toDouble() / done.elapsedMs)}x real time), " +
            "windows ${windows.map { it.startMs to it.endMs }}, 'country' ${heard.count { it == "country" }} times of ${2 * repeats}")
        Log.i(TAG, "long clip phrases: $phrases")
        assertTrue(windows.size >= 3)
        assertTrue(windows.last().last)
        windows.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        var previous = 0L
        for (p in phrases) {
            assertTrue("$p after $previous", p.startMs >= previous && p.endMs >= p.startMs)
            previous = p.endMs
        }
        // 308 MP3 frames of 576 samples at 16 kHz a repeat: 11.088 s.
        val expectedMs = 11_088L * repeats
        assertTrue("${windows.last().endMs}", kotlin.math.abs(windows.last().endMs - expectedMs) < 500)
        // Nothing doubled at an edge (never more than the clip holds), nothing lost (at most one repeat's worth missed).
        val countries = heard.count { it == "country" }
        assertTrue("'country' $countries times of ${2 * repeats}", countries in (2 * repeats - 2)..(2 * repeats))
        val fellows = heard.count { it == "fellow" }
        assertTrue("'fellow' $fellows times of $repeats", fellows in (repeats - 1)..repeats)

        // Starting near the end costs decoding what comes before it.
        val t0 = System.nanoTime()
        MediaCodecAudio.open(clip, done.endMs - 1_000).use { a ->
            // While it skips, a read gives 0 every so often (a moment to see a cancel), then the samples.
            var n = 0
            while (n == 0) n = a.read(FloatArray(16), 0, 16)
            assertTrue(n > 0)
        }
        Log.i(TAG, "long clip: a start at ${done.endMs - 1_000} ms took ${(System.nanoTime() - t0) / 1_000_000} ms to reach")

        // Resumed from the second window's start, as after the app was killed there: the same phrases, at the same times.
        val from = windows[1].startMs
        val resumed = mutableListOf<SpeechWindow>()
        val again = Recognisers.phone().recognise(SpeechRequest(clip, model, "en", startMs = from)) { resumed += it }
        val rest = resumed.flatMap { it.phrases }
        val expected = phrases.filter { it.startMs >= from }
        Log.i(TAG, "long clip resumed from $from ms: ${again.endMs - from} ms of audio in ${again.elapsedMs} ms; first ${rest.take(2)}, expected ${expected.take(2)}")
        assertEquals(from, resumed.first().startMs)
        assertTrue("${resumed.last()}", kotlin.math.abs(windows.last().endMs - resumed.last().endMs) <= 20)
        assertEquals(expected.size, rest.size)
        expected.zip(rest).forEach { (a, b) ->
            assertEquals(words(a.text), words(b.text))
            // The times are whisper.cpp's estimates (to the second, here) and move with where the window
            // starts: a resumed run's windows lie elsewhere. The phrases, their text and order are the same.
            assertTrue("$a against $b", kotlin.math.abs(a.startMs - b.startMs) <= 1_500 && kotlin.math.abs(a.endMs - b.endMs) <= 1_500)
        }
    }

    /**
     * A recognition resumed far into a long MP3 decodes the part before its start and drops it.
     * A cancel during that skip stops it within a moment (issue #83), and the decoder is closed
     * (issue #77): jfk.mp3's frames 64 times over (about 12 minutes), resumed 30 s before its end.
     */
    @Test
    fun aCancelWhileAResumedStartIsReachedStopsPromptlyAndClosesTheDecoder() = runBlocking {
        val clip = File(context.cacheDir, "speech-test-twelve-minutes.mp3")
        repeatFrames(asset("jfk.mp3").readBytes(), 64, clip)
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val reads = AtomicInteger()
        val counted = SpeechAudioOpener { f, start ->
            val a = MediaCodecAudio.open(f, start)
            opened.incrementAndGet()
            object : SpeechAudio by a {
                override fun read(into: FloatArray, offset: Int, length: Int): Int = a.read(into, offset, length).also { reads.incrementAndGet() }
                override fun close() {
                    closed.incrementAndGet()
                    a.close()
                }
            }
        }
        val recogniser = WindowedRecogniser(WhisperEngine(), counted)
        val job = async(Dispatchers.Default) { recogniser.recognise(SpeechRequest(clip, model, "en", startMs = 11_088L * 64 - 30_000)) }
        // The skip is under way once the decoder is open and the first read has begun.
        withTimeout(60_000) { while (opened.get() == 0) delay(10) }
        delay(300)
        assertTrue("the skip ended before it could be cancelled", job.isActive)
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val returned = (System.nanoTime() - t0) / 1_000_000
        Log.i(TAG, "cancel during the skip: returned in $returned ms after $reads reads")
        assertTrue("returned in $returned ms", returned < 1_500)
        assertEquals(1, opened.get())
        assertEquals("the decoder is closed", 1, closed.get())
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
        // jfk.wav's samples ten times over (110 s), so the second window is a long one.
        val wav = asset("jfk.wav").readBytes()
        val at = (12 until wav.size - 8).first { String(wav, it, 4, Charsets.US_ASCII) == "data" }
        val data = wav.copyOfRange(at + 8, wav.size)
        val long = File(context.cacheDir, "speech-test-long.wav")
        long.outputStream().use { out ->
            val size = data.size * 10
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + size); put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(size)
            }.array()
            out.write(header)
            repeat(10) { out.write(data) }
        }
        val windows = mutableListOf<SpeechWindow>()
        val job = async(Dispatchers.Default) {
            Recognisers.phone().recognise(SpeechRequest(long, model, "en")) { synchronized(windows) { windows += it } }
        }
        // Once the first window is given, whisper.cpp is busy with the second, 80 s or more of audio.
        withTimeout(600_000) { while (synchronized(windows) { windows.isEmpty() } && job.isActive) delay(20) }
        delay(300)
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
