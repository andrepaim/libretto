package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.flow.Flow
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.Phrase
import libretto.core.transcript.SpeechModel
import java.io.File

// The seams of the transcript queue. The speech package (another agent's) is joined to them by a
// thin adapter; nothing here depends on it.

/** A speech model on the phone, checked and ready to load: what it is, and its file. */
data class ReadyModel(val model: SpeechModel, val file: File)

/** "Is a model ready": the model the person chose, when it is on the phone and checked; null when none is. */
fun interface ModelGate {
    suspend fun ready(): ReadyModel?
}

/** One audio file to recognise. */
data class RecognitionRequest(
    /** The part's file on the phone. */
    val audio: File,
    val model: ReadyModel,
    /** The language to recognise, a code as `TranscriptLanguage` gives it, or null: detect it. */
    val language: String?,
    /** Where to start, in milliseconds from the start of the file: 0, or where an earlier run's last window ended. */
    val startMs: Long,
)

/**
 * One window of recognition: its [phrases], times in milliseconds from the start of the file
 * (not of the window), and the audio heard up to [throughMs]. The next window starts there; a run
 * resumed from [throughMs] goes on as if it had not stopped. [durationMs] is the file's length as
 * decoded, once known; [detectedLanguage] the language heard, when the request asked to detect it.
 * Phrases may be loose at the window's edges (`PartTranscript.withWindow` says what is tidied).
 */
data class RecognisedWindow(
    val phrases: List<Phrase>,
    val throughMs: Long,
    val durationMs: Long? = null,
    val detectedLanguage: String? = null,
)

/** Why recognition could not go on. */
class RecognitionFailure(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** The model is missing or cannot be loaded: no part can be recognised until one is ready. */
        NO_MODEL,

        /** This file cannot be decoded. */
        DAMAGED_AUDIO,

        /** No room left for the recogniser's own files. */
        NO_STORAGE,

        /** Anything else the recogniser reports. */
        RECOGNISER,
    }
}

/** The recogniser: one audio file at a time, window by window. */
interface PartRecogniser {
    /**
     * Recognises [request]'s file from [RecognitionRequest.startMs] to its end, calling
     * [onWindow] after each window, in order, and [onProgress] in between with how far it has got
     * (milliseconds from the start of the file). Returns the file's length in milliseconds (null
     * when not known) once its end is reached.
     *
     * Cancelling the calling coroutine stops it soon (within a window), with a
     * `CancellationException`. It throws [RecognitionFailure] when it cannot go on, and lets an
     * exception thrown by [onWindow] (no room to keep the window) pass through unchanged.
     */
    suspend fun recognise(request: RecognitionRequest, onWindow: suspend (RecognisedWindow) -> Unit, onProgress: (Long) -> Unit = {}): Long?
}

/**
 * A part's finished file on the phone, and what its bytes are. [recognisable] is false while it is
 * being replaced (a changed file downloaded again, issue #87): it still plays and its bytes still
 * judge its transcript, but it is not recognised, since other bytes are on their way.
 */
data class AudioOnPhone(val file: File, val identity: AudioIdentity, val recognisable: Boolean = true)

/** The recordings' audio as the transcript queue sees it: in the app, the library's downloads ([LibraryAudio]). */
interface TranscriptAudio {
    /** Recording [id] as the shelf describes it (its parts, its language), or null when it is not on the shelf. */
    suspend fun recording(id: String): RecordingInfo?

    /** [id]'s parts on the phone, in listening order (null for a part with no checked file), now and at each change. */
    fun onPhone(id: String): Flow<List<AudioOnPhone?>>

    /** The part of [id]'s stored place, when it has one: where a transcript asked for while not listening starts. */
    suspend fun placePart(id: String): Int? = null
}

/**
 * What runs the queue when the app is not in front: the foreground service, in the app (the
 * screens agent's). Without one, the queue runs in its own scope.
 */
fun interface TranscriptRunner {
    /**
     * There is something to recognise: arrange for [TranscriptQueue.runAll] to be called, now or
     * soon. Called whenever work arrives while no run is under way; a run under way takes it in.
     * Each call must lead to one more call of `runAll` (they wait for each other), even when it
     * comes while a run is ending.
     */
    fun wake()
}
