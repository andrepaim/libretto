package io.github.andrepaim.libretto.speech

import java.io.Closeable
import java.io.File

/** A way to stop one engine call from another thread; [onStop] actions run once, on [stop]. */
class SpeechStop {
    private val actions = mutableListOf<() -> Unit>()

    @Volatile var stopped = false
        private set

    fun onStop(action: () -> Unit) {
        val now = synchronized(this) {
            if (!stopped) actions += action
            stopped
        }
        if (now) action()
    }

    fun stop() {
        val run = synchronized(this) {
            if (stopped) return
            stopped = true
            actions.toList().also { actions.clear() }
        }
        run.forEach { it() }
    }
}

/**
 * What hears one clip: whisper.cpp through [NativeWhisper] on the phone ([WhisperEngine]), a
 * stand-in in the tests.
 */
interface SpeechEngine {
    /**
     * Recognises [samples], 16 kHz mono in [-1, 1], at most ten minutes, blocking the calling
     * thread. Phrase times are from the first sample. [language] null means detect it. [progress]
     * gets 0 to 100. Once [stop] is stopped the call ends promptly with a
     * `java.util.concurrent.CancellationException`. Throws [SpeechFailure].
     */
    fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase>
}

/** An audio file decoded to 16 kHz mono samples, read in order from where it was opened. */
interface SpeechAudio : Closeable {
    /** The file's length as its header gives it, or null. */
    val durationMs: Long?

    /**
     * Reads up to [length] samples into [into] from [offset], blocking; -1 at the end of the audio.
     * May return 0 while it is still reaching the start it was opened at, so that a caller can stop
     * between reads; it is then called again.
     */
    fun read(into: FloatArray, offset: Int, length: Int): Int
}

/** Opens [file] for reading from [startMs]: the first sample read is the one at [startMs]. Throws [SpeechFailure] with [SpeechFailure.Kind.AUDIO]. */
fun interface SpeechAudioOpener {
    fun open(file: File, startMs: Long): SpeechAudio
}
