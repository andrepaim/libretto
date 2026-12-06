// The windows, the speech thread and the cancellation follow DistillPod's TranscriptionRepository.kt
// (app/src/main/java/dev/distillpod/android/data/) at commit 8b204f715d3d175b49089420c0f31e17b79effee
// (GPL-3.0-only): two-minute windows, one native recognition at a time on one daemon thread of
// normal priority, cancellation by whisper.cpp's abort callback. New here: the short first window,
// the edge rule (PhraseCut) in place of DistillPod's overlap and text trimming, and decoding the
// file once, in order, instead of decoding each window to a WAV file.
package io.github.andrepaim.libretto.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The [Recogniser]: decodes the file once, in order, from the request's start, and gives the
 * engine one window of audio at a time ([SpeechWindows]: 30 seconds first, then two minutes), so
 * memory holds one window (two minutes are 7.7 MB of samples), whatever the file's length.
 * [PhraseCut] decides each window's phrases and where the next starts; the audio between that
 * point and the window's end is kept and heard again, not decoded again.
 */
class WindowedRecogniser(
    private val engine: SpeechEngine,
    private val audio: SpeechAudioOpener,
    private val windows: SpeechWindows = SpeechWindows(),
    private val nanoTime: () -> Long = System::nanoTime,
) : Recogniser {
    override suspend fun recognise(
        request: SpeechRequest,
        onProgress: (SpeechProgress) -> Unit,
        onWindow: suspend (SpeechWindow) -> Unit,
    ): SpeechDone = turn.withLock {
        val began = nanoTime()
        if (!request.model.isFile) throw SpeechFailure(SpeechFailure.Kind.MODEL, "no model at ${request.model}")
        if (!request.audio.isFile) throw SpeechFailure(SpeechFailure.Kind.AUDIO, "no audio at ${request.audio}")
        val source = open(request)
        try {
            run(request, source, onProgress, onWindow, began)
        } finally {
            // Also after a cancel: a plain withContext would throw at once and never close it.
            close(source)
        }
    }

    /**
     * Opens the request's audio on an IO thread. A cancel that comes while it opens cannot stop
     * the opening, and withContext then throws away what it opened: that is closed here.
     */
    private suspend fun open(request: SpeechRequest): SpeechAudio {
        val opened = AtomicReference<SpeechAudio?>(null)
        try {
            return withContext(Dispatchers.IO) { audio.open(request.audio, request.startMs).also { opened.set(it) } }
        } catch (e: CancellationException) {
            opened.get()?.let { close(it) }
            throw e
        }
    }

    private suspend fun close(source: SpeechAudio) = withContext(NonCancellable + Dispatchers.IO) { runCatching { source.close() } }

    private suspend fun run(
        request: SpeechRequest,
        source: SpeechAudio,
        onProgress: (SpeechProgress) -> Unit,
        onWindow: suspend (SpeechWindow) -> Unit,
        began: Long,
    ): SpeechDone {
        val duration = source.durationMs
        var start = request.startMs
        // The samples from `start` that the last window read but did not give phrases for.
        var carry = FloatArray(0)
        var count = 0
        var phrases = 0
        var furthest = start
        val report = { doneMs: Long ->
            if (doneMs > furthest) furthest = doneMs
            onProgress(SpeechProgress(furthest, duration))
        }
        report(start)
        while (true) {
            coroutineContext.ensureActive()
            val lengthMs = if (count == 0) windows.firstMs else windows.nextMs
            val samples = FloatArray((lengthMs * SAMPLES_PER_MS).toInt())
            carry.copyInto(samples)
            val filled = withContext(Dispatchers.IO) { fill(source, samples, carry.size) }
            val ended = filled < samples.size
            if (filled == 0) {
                onWindow(SpeechWindow(start, start, emptyList(), last = true, durationMs = duration))
                report(start)
                return SpeechDone(request.startMs, start, count + 1, phrases, (nanoTime() - began) / 1_000_000)
            }
            val heardMs = (filled / SAMPLES_PER_MS).toLong()
            val clip = when {
                filled < MIN_SAMPLES -> samples.copyOf(MIN_SAMPLES)
                filled < samples.size -> samples.copyOf(filled)
                else -> samples
            }
            val windowStart = start
            val raw = hear(request, clip) { percent -> report(windowStart + heardMs * percent / 100) }
            val cut = PhraseCut.cut(raw, start, heardMs, ended, windows)
            count++
            phrases += cut.phrases.size
            onWindow(SpeechWindow(start, cut.nextMs, cut.phrases, last = ended, durationMs = duration))
            if (ended) {
                report(cut.nextMs)
                return SpeechDone(request.startMs, cut.nextMs, count, phrases, (nanoTime() - began) / 1_000_000)
            }
            val from = ((cut.nextMs - start) * SAMPLES_PER_MS).toInt()
            carry = samples.copyOfRange(from, filled)
            start = cut.nextMs
        }
    }

    /** Fills [into] from [from] with the next samples, a second at a time so a cancellation is seen soon. */
    private suspend fun fill(source: SpeechAudio, into: FloatArray, from: Int): Int {
        var at = from
        while (at < into.size) {
            coroutineContext.ensureActive()
            val n = source.read(into, at, minOf(READ_SAMPLES, into.size - at))
            if (n < 0) break
            at += n
        }
        return at
    }

    /** Runs the engine on the speech thread; cancelling the coroutine stops it and does not wait for it. */
    private suspend fun hear(request: SpeechRequest, clip: FloatArray, progress: (Int) -> Unit): List<SpeechPhrase> =
        suspendCancellableCoroutine { continuation ->
            val stop = SpeechStop()
            continuation.invokeOnCancellation { stop.stop() }
            speechThread.execute {
                try {
                    if (stop.stopped) throw java.util.concurrent.CancellationException("stopped before it started")
                    val heard = engine.transcribe(request.model, clip, request.language, stop) { if (continuation.isActive) progress(it) }
                    continuation.resume(heard)
                } catch (e: Throwable) {
                    continuation.resumeWithException(e)
                }
            }
        }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val SAMPLES_PER_MS = SAMPLE_RATE / 1000

        /** whisper.cpp ignores a clip under one second; a shorter one is padded with silence to this. */
        private const val MIN_SAMPLES = SAMPLE_RATE * 3 / 2

        /** Audio is decoded a second at a time between checks for a cancellation. */
        private const val READ_SAMPLES = SAMPLE_RATE

        /** One recognition at a time in the process, whichever instance asks. */
        private val turn = Mutex()

        /**
         * The one thread native recognition runs on, as DistillPod's: a daemon of normal priority.
         * whisper.cpp starts its own worker threads from it (min(4, cores), see WhisperBridge.cpp).
         */
        private val speechThread = Executors.newSingleThreadExecutor { Thread(it, "libretto-speech").apply { isDaemon = true } }
    }
}
