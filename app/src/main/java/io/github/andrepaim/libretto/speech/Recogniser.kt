package io.github.andrepaim.libretto.speech

import java.io.File

/** One phrase heard in an audio file: its text and where it is, in milliseconds from the start of the file. */
data class SpeechPhrase(val startMs: Long, val endMs: Long, val text: String) {
    init {
        require(startMs >= 0 && endMs >= startMs) { "a phrase from $startMs to $endMs ms" }
    }
}

/**
 * What to recognise: [audio] (any file Android's decoders read: LibriVox MP3s, WAV, Ogg, M4A),
 * with the whisper.cpp model in [model] (a checked file from [SpeechModels.ready]), in [language]
 * (a whisper language code such as `en`, `de`, `pt`; null to let the model detect it in each
 * window), from [startMs] in the file to its end. A caller resuming a half-done file passes the
 * [SpeechWindow.endMs] of the last window it saved.
 */
data class SpeechRequest(val audio: File, val model: File, val language: String?, val startMs: Long = 0) {
    init {
        require(startMs >= 0) { "start at $startMs ms" }
    }
}

/**
 * One window's result, delivered as soon as it is ready. Its [phrases] are every phrase that
 * starts in [startMs, endMs), in order, none overlapping the next, with times from the start of
 * the file. Everything before [endMs] is done: a caller can save the phrases with [endMs] as its
 * checkpoint, and a later [SpeechRequest] from [endMs] continues with no phrase lost or doubled.
 * [last] is true for the window that reached the end of the file (then [endMs] is where the audio
 * ended). [durationMs] is the file's length as its header gives it, null when it gives none.
 */
data class SpeechWindow(
    val startMs: Long,
    val endMs: Long,
    val phrases: List<SpeechPhrase>,
    val last: Boolean,
    val durationMs: Long?,
)

/**
 * How far a recognition is: the audio up to [doneMs] has been heard (an estimate inside a window,
 * never going back), of [durationMs] when the file says how long it is.
 */
data class SpeechProgress(val doneMs: Long, val durationMs: Long?)

/** The end of one recognition: from [startMs] to [endMs] (the end of the audio), in [windows] windows, taking [elapsedMs]. */
data class SpeechDone(val startMs: Long, val endMs: Long, val windows: Int, val phrases: Int, val elapsedMs: Long)

/** Why a recognition stopped short of the end. Cancelling is not one: it is a `CancellationException`. */
class SpeechFailure(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** The audio file is missing, has no audio track, or cannot be decoded. */
        AUDIO,

        /** The model file is missing or whisper.cpp could not load it. */
        MODEL,

        /** whisper.cpp does not know the language code. */
        LANGUAGE,

        /** whisper.cpp failed on a window. */
        RECOGNITION,
    }
}

/**
 * Turns one audio file into timed phrases, on the phone, window by window. Nothing here knows
 * about recordings, books or screens.
 */
interface Recogniser {
    /**
     * Recognises [request]. [onWindow] gets each window's phrases as soon as they are ready, in
     * order (the recognition waits for it: a caller can save a checkpoint there); [onProgress] is
     * called often, from the recognition's own thread, and must be quick.
     *
     * Cancelling the coroutine stops the recognition promptly (within one step of whisper.cpp's
     * work or one second of decoding) and throws `CancellationException`; windows already
     * delivered stay delivered. Recognitions never run at the same time: a second call waits until
     * the first has finished or been cancelled. Throws [SpeechFailure].
     */
    suspend fun recognise(
        request: SpeechRequest,
        onProgress: (SpeechProgress) -> Unit = {},
        onWindow: suspend (SpeechWindow) -> Unit = {},
    ): SpeechDone
}
