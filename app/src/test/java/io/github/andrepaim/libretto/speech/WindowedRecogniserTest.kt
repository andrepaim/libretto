package io.github.andrepaim.libretto.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The recogniser's windows over a made-up file whose every sample says when it is (its value is
 * its millisecond plus one, zero is padding), and an engine that "hears" the phrases a test says
 * the file holds, as whisper.cpp would: whole where the window holds them, cut short at its end.
 */
class WindowedRecogniserTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rules = SpeechWindows(firstMs = 30_000, nextMs = 120_000, minAdvanceMs = 5_000, silentOverlapMs = 2_000)

    /** A file of [durationMs]; [opened] records each opening's start. */
    private inner class Files(val durationMs: Long, val headerDuration: Boolean = true, val readDelayMs: Long = 0) : SpeechAudioOpener {
        val opened = mutableListOf<Long>()
        val reads = mutableListOf<Int>()
        override fun open(file: File, startMs: Long): SpeechAudio {
            if (!file.isFile) throw SpeechFailure(SpeechFailure.Kind.AUDIO, "no file")
            opened += startMs
            return object : SpeechAudio {
                var next = startMs * 16
                val end = this@Files.durationMs * 16
                override val durationMs: Long? get() = if (headerDuration) this@Files.durationMs else null
                override fun read(into: FloatArray, offset: Int, length: Int): Int {
                    if (next >= end) return -1
                    if (readDelayMs > 0) Thread.sleep(readDelayMs)
                    synchronized(reads) { reads += length }
                    val n = minOf(length.toLong(), end - next).toInt()
                    for (i in 0 until n) into[offset + i] = ((next + i) / 16 + 1).toFloat()
                    next += n
                    return n
                }
                override fun close() {}
            }
        }
    }

    /** Hears [truth] (times from the start of the file) in each window it is given. */
    private open class TruthEngine(val truth: List<SpeechPhrase>) : SpeechEngine {
        val windows = mutableListOf<Pair<Long, Long>>()
        val languages = mutableListOf<String?>()
        val sizes = mutableListOf<Int>()
        override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
            languages += language
            sizes += samples.size
            val start = samples[0].toLong() - 1
            val real = samples.indexOfFirst { it == 0f }.let { if (it < 0) samples.size else it }
            val end = start + real / 16
            windows += start to end
            progress(50)
            val heard = truth.filter { it.endMs > start && it.startMs < end }.map {
                val s = maxOf(it.startMs, start) - start
                val e = minOf(it.endMs, end) - start
                val text = if (it.startMs < start || it.endMs > end) "(part of ${it.text})" else it.text
                SpeechPhrase(s, e, text)
            }
            progress(100)
            return heard
        }
    }

    /** Phrases of 3 to 7 seconds with short pauses, over [durationMs]. */
    private fun speech(durationMs: Long): List<SpeechPhrase> {
        val out = mutableListOf<SpeechPhrase>()
        var t = 300L
        var n = 0
        while (true) {
            val len = 3_000L + (n * 1_337L) % 4_000
            if (t + len > durationMs - 200) break
            out += SpeechPhrase(t, t + len, "Phrase number $n.")
            t += len + 250 + (n % 3) * 150
            n++
        }
        return out
    }

    private val audio by lazy { tmp.newFile("part.mp3") }
    private val model by lazy { tmp.newFile("ggml-tiny.bin") }

    private fun recogniser(engine: SpeechEngine, files: SpeechAudioOpener) = WindowedRecogniser(engine, files, rules)

    private fun checkChain(windows: List<SpeechWindow>, startMs: Long, endMs: Long) {
        assertEquals(startMs, windows.first().startMs)
        for (i in 1 until windows.size) assertEquals("window $i starts where ${i - 1} ended", windows[i - 1].endMs, windows[i].startMs)
        assertTrue(windows.last().last)
        assertTrue(windows.dropLast(1).none { it.last })
        assertEquals(endMs, windows.last().endMs)
        var prev = startMs
        for (w in windows) for (p in w.phrases) {
            assertTrue("$p inside $w", p.startMs >= w.startMs && p.startMs < w.endMs && p.endMs <= w.endMs)
            assertTrue("$p after $prev", p.startMs >= prev)
            prev = p.endMs
        }
    }

    @Test
    fun `every phrase of a long file comes once, whole, with its own times`() = runBlocking {
        val duration = 10 * 60_000L + 1_234
        val truth = speech(duration)
        val engine = TruthEngine(truth)
        val windows = mutableListOf<SpeechWindow>()
        val done = recogniser(engine, Files(duration)).recognise(SpeechRequest(audio, model, "en")) { windows += it }
        checkChain(windows, 0, duration)
        assertEquals(truth, windows.flatMap { it.phrases })
        assertEquals(duration, done.endMs)
        assertEquals(windows.size, done.windows)
        assertEquals(truth.size, done.phrases)
        assertTrue(windows.all { it.durationMs == duration })
        // A short first window, then long ones; never more than one window of audio at a time.
        assertEquals(30_000L, engine.windows.first().let { it.second - it.first })
        assertEquals(120_000L, engine.windows[1].let { it.second - it.first })
        assertTrue(engine.sizes.all { it <= 120_000 * 16 })
        assertEquals(listOf("en"), engine.languages.distinct())
    }

    @Test
    fun `a recognition resumed from a saved window ends with the same phrases`() = runBlocking {
        val duration = 6 * 60_000L
        val truth = speech(duration)
        val files = Files(duration)
        val saved = mutableListOf<SpeechWindow>()
        val first = async(Dispatchers.Default) {
            recogniser(TruthEngine(truth), files).recognise(SpeechRequest(audio, model, "en")) {
                saved += it
                if (saved.size == 2) throw CancellationException("the app was killed")
            }
        }
        try {
            first.await()
            fail("expected the first run to stop")
        } catch (_: CancellationException) {
        }
        val from = saved.last().endMs
        val rest = mutableListOf<SpeechWindow>()
        recogniser(TruthEngine(truth), files).recognise(SpeechRequest(audio, model, "en", startMs = from)) { rest += it }
        assertEquals(listOf(0L, from), files.opened)
        checkChain(saved + rest, 0, duration)
        assertEquals(truth, (saved + rest).flatMap { it.phrases })
    }

    @Test
    fun `a resumed recognition starts with a short window too`() = runBlocking {
        val engine = TruthEngine(speech(200_000))
        recogniser(engine, Files(200_000)).recognise(SpeechRequest(audio, model, null, startMs = 50_000))
        assertEquals(50_000L to 80_000L, engine.windows.first())
        assertEquals(listOf<String?>(null), engine.languages.distinct())
    }

    @Test
    fun `a file with no speech is done, window after window`() = runBlocking {
        val windows = mutableListOf<SpeechWindow>()
        val done = recogniser(TruthEngine(emptyList()), Files(300_000)).recognise(SpeechRequest(audio, model, "en")) { windows += it }
        checkChain(windows, 0, 300_000)
        assertTrue(windows.all { it.phrases.isEmpty() })
        assertEquals(0, done.phrases)
    }

    @Test
    fun `a clip shorter than whisper's least is padded with silence, and keeps its own length`() = runBlocking {
        val engine = TruthEngine(listOf(SpeechPhrase(100, 600, "Hi.")))
        val windows = mutableListOf<SpeechWindow>()
        recogniser(engine, Files(700)).recognise(SpeechRequest(audio, model, "en")) { windows += it }
        assertEquals(listOf(SpeechWindow(0, 700, listOf(SpeechPhrase(100, 600, "Hi.")), last = true, durationMs = 700)), windows)
        assertTrue(engine.sizes.single() >= 16_000)
    }

    @Test
    fun `a start past the end gives one empty last window`() = runBlocking {
        val engine = TruthEngine(emptyList())
        val windows = mutableListOf<SpeechWindow>()
        recogniser(engine, Files(10_000)).recognise(SpeechRequest(audio, model, "en", startMs = 20_000)) { windows += it }
        assertEquals(listOf(SpeechWindow(20_000, 20_000, emptyList(), last = true, durationMs = 10_000)), windows)
        assertTrue(engine.windows.isEmpty())
    }

    @Test
    fun `a file without a duration in its header still ends where its audio ends`() = runBlocking {
        val windows = mutableListOf<SpeechWindow>()
        val progress = mutableListOf<SpeechProgress>()
        recogniser(TruthEngine(speech(100_000)), Files(100_000, headerDuration = false))
            .recognise(SpeechRequest(audio, model, "en"), onProgress = { progress += it }) { windows += it }
        assertTrue(windows.all { it.durationMs == null })
        assertEquals(100_000, windows.last().endMs)
        assertTrue(progress.all { it.durationMs == null })
    }

    @Test
    fun `progress goes forward from the start to the end of the file`() = runBlocking {
        val progress = mutableListOf<SpeechProgress>()
        recogniser(TruthEngine(speech(400_000)), Files(400_000))
            .recognise(SpeechRequest(audio, model, "en", startMs = 10_000), onProgress = { progress += it })
        assertTrue(progress.size > 4)
        assertTrue(progress.zipWithNext().all { (a, b) -> b.doneMs >= a.doneMs })
        assertTrue(progress.first().doneMs >= 10_000)
        assertEquals(SpeechProgress(400_000, 400_000), progress.last())
    }

    @Test
    fun `cancelling stops the engine at once`() = runBlocking {
        val stopped = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val engine = object : SpeechEngine {
            override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
                stop.onStop { stopped.countDown() }
                entered.complete(Unit)
                // Blocks as native inference does, until it is told to stop.
                if (!stopped.await(30, TimeUnit.SECONDS)) error("never stopped")
                throw java.util.concurrent.CancellationException("stopped")
            }
        }
        val job = launch(Dispatchers.Default) { recogniser(engine, Files(600_000)).recognise(SpeechRequest(audio, model, "en")) }
        withTimeout(10_000) { entered.await() }
        val t0 = System.nanoTime()
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertTrue(stopped.await(1, TimeUnit.SECONDS))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    @Test
    fun `cancelling while the audio is decoded stops within a second of audio`() = runBlocking {
        // Decoding is slow here: 50 ms for each second of audio, so a window takes 1.5 s or more.
        val files = Files(3_600_000, readDelayMs = 50)
        val engine = TruthEngine(emptyList())
        val job = launch(Dispatchers.Default) { recogniser(engine, files).recognise(SpeechRequest(audio, model, "en")) }
        withTimeout(10_000) { while (synchronized(files.reads) { files.reads.size } < 3) kotlinx.coroutines.delay(5) }
        withTimeout(500) { job.cancelAndJoin() }
        assertTrue(engine.windows.isEmpty())
        assertTrue(synchronized(files.reads) { files.reads.size } < 10)
        assertTrue(files.reads.all { it <= 16_000 })
    }

    /** Files that count every decoder opened and closed; [openGate], when set, holds each open until it is counted down. */
    private inner class CountedFiles(durationMs: Long, val openGate: CountDownLatch? = null) : SpeechAudioOpener {
        private val inner = Files(durationMs)
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val opening = CompletableDeferred<Unit>()
        override fun open(file: File, startMs: Long): SpeechAudio {
            opening.complete(Unit)
            openGate?.await(30, TimeUnit.SECONDS)
            val a = inner.open(file, startMs)
            opens.incrementAndGet()
            return object : SpeechAudio by a {
                override fun close() {
                    closes.incrementAndGet()
                    a.close()
                }
            }
        }
    }

    @Test
    fun `cancelling while the engine hears a window closes the decoder`() = runBlocking {
        val stopped = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val engine = object : SpeechEngine {
            override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
                stop.onStop { stopped.countDown() }
                entered.complete(Unit)
                if (!stopped.await(30, TimeUnit.SECONDS)) error("never stopped")
                throw java.util.concurrent.CancellationException("stopped")
            }
        }
        val files = CountedFiles(600_000)
        val job = launch(Dispatchers.Default) { recogniser(engine, files).recognise(SpeechRequest(audio, model, "en")) }
        withTimeout(10_000) { entered.await() }
        withTimeout(2_000) { job.cancelAndJoin() }
        assertEquals(1, files.opens.get())
        assertEquals("every decoder opened is closed", files.opens.get(), files.closes.get())
    }

    @Test
    fun `cancelling while the decoder is being opened closes it once it is open`() = runBlocking {
        val gate = CountDownLatch(1)
        val files = CountedFiles(600_000, openGate = gate)
        val job = launch(Dispatchers.Default) { recogniser(TruthEngine(emptyList()), files).recognise(SpeechRequest(audio, model, "en")) }
        withTimeout(10_000) { files.opening.await() }
        job.cancel()
        gate.countDown()
        withTimeout(2_000) { job.join() }
        assertEquals(1, files.opens.get())
        assertEquals("every decoder opened is closed", files.opens.get(), files.closes.get())
    }

    @Test
    fun `a source still reaching its start gives nothing for a while, and a cancel stops it`() = runBlocking {
        // As MediaCodecAudio skipping to a resumed start: 0 from each read, 50 ms each, for a long time.
        val reads = AtomicInteger()
        val closes = AtomicInteger()
        val files = SpeechAudioOpener { _, _ ->
            object : SpeechAudio {
                override val durationMs: Long? = 3_600_000
                override fun read(into: FloatArray, offset: Int, length: Int): Int {
                    reads.incrementAndGet()
                    Thread.sleep(50)
                    return 0
                }
                override fun close() {
                    closes.incrementAndGet()
                }
            }
        }
        val engine = TruthEngine(emptyList())
        val job = launch(Dispatchers.Default) { recogniser(engine, files).recognise(SpeechRequest(audio, model, "en", startMs = 3_000_000)) }
        withTimeout(10_000) { while (reads.get() < 3) kotlinx.coroutines.delay(5) }
        withTimeout(500) { job.cancelAndJoin() }
        assertTrue(engine.windows.isEmpty())
        assertEquals(1, closes.get())
    }

    @Test
    fun `two recognitions never run at the same time`() = runBlocking {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val engine = object : TruthEngine(speech(150_000)) {
            override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
                most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                try {
                    Thread.sleep(20)
                    return super.transcribe(model, samples, language, stop, progress)
                } finally {
                    running.decrementAndGet()
                }
            }
        }
        val windows = List(3) { mutableListOf<SpeechWindow>() }
        coroutineScope {
            (0 until 3).map { i ->
                async(Dispatchers.Default) {
                    // Separate instances share the one speech thread and the one turn.
                    recogniser(engine, Files(150_000)).recognise(SpeechRequest(audio, model, "en")) { windows[i] += it }
                }
            }.awaitAll()
        }
        assertEquals(1, most.get())
        windows.forEach { assertEquals(150_000, it.last().endMs) }
    }

    @Test
    fun `a missing audio file or model fails before any work`() = runBlocking {
        val engine = TruthEngine(emptyList())
        try {
            recogniser(engine, Files(1_000)).recognise(SpeechRequest(File(tmp.root, "none.mp3"), model, "en"))
            fail()
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.AUDIO, e.kind)
        }
        try {
            recogniser(engine, Files(1_000)).recognise(SpeechRequest(audio, File(tmp.root, "none.bin"), "en"))
            fail()
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.MODEL, e.kind)
        }
        assertTrue(engine.windows.isEmpty())
    }

    @Test
    fun `a failure in the engine ends the recognition, after the windows already given`() = runBlocking {
        var calls = 0
        val engine = object : TruthEngine(speech(300_000)) {
            override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
                if (++calls == 2) throw SpeechFailure(SpeechFailure.Kind.RECOGNITION, "failed")
                return super.transcribe(model, samples, language, stop, progress)
            }
        }
        val windows = mutableListOf<SpeechWindow>()
        try {
            recogniser(engine, Files(300_000)).recognise(SpeechRequest(audio, model, "en")) { windows += it }
            fail()
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.RECOGNITION, e.kind)
        }
        assertEquals(1, windows.size)
        assertNull(windows.single().takeIf { it.last })
    }
}
