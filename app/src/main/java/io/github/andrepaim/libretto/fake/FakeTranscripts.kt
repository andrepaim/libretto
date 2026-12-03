package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.transcripts.AudioOnPhone
import io.github.andrepaim.libretto.transcripts.ReadyModel
import io.github.andrepaim.libretto.transcripts.RecognisedWindow
import io.github.andrepaim.libretto.transcripts.PartRecogniser
import io.github.andrepaim.libretto.transcripts.RecognitionFailure
import io.github.andrepaim.libretto.transcripts.RecognitionRequest
import io.github.andrepaim.libretto.transcripts.ModelGate
import io.github.andrepaim.libretto.transcripts.TranscriptAudio
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Transcripts
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

// Stand-ins for the transcript queue's seams (transcripts/), for the JVM tests and the screens'
// tests. None of them decodes audio or loads a model; the phrases are invented.

/**
 * A recogniser that hears [script]'s phrases in a file [lengthOf] long, delivered in windows of
 * [windowMs] from the request's start. Before each window it waits for [gate] (a test holds
 * it to stop recognition part-way); [failAt] makes it fail. It records every request and how
 * many ran at once.
 */
class FakePartRecogniser(
    private val lengthOf: (File) -> Long,
    private val script: (File) -> List<Phrase> = { f -> invented(f.name, lengthOf(f)) },
    private val windowMs: Long = 1_000,
) : PartRecogniser {
    val requests: MutableList<RecognitionRequest> = Collections.synchronizedList(ArrayList())
    @Volatile var running = 0
        private set
    @Volatile var mostAtOnce = 0
        private set

    /** Waited for before each window: given the request and the window's start. */
    @Volatile var gate: suspend (RecognitionRequest, Long) -> Unit = { _, _ -> }

    /** A failure to throw at a window's start, or null. */
    @Volatile var failAt: (RecognitionRequest, Long) -> RecognitionFailure? = { _, _ -> null }

    override suspend fun recognise(request: RecognitionRequest, onWindow: suspend (RecognisedWindow) -> Unit, onProgress: (Long) -> Unit): Long? {
        requests += request
        synchronized(this) {
            running++
            mostAtOnce = maxOf(mostAtOnce, running)
        }
        try {
            val length = lengthOf(request.audio)
            val phrases = script(request.audio)
            var at = request.startMs
            while (at < length) {
                yield()
                gate(request, at)
                failAt(request, at)?.let { throw it }
                val end = minOf(at + windowMs, length)
                onProgress(at + (end - at) / 2)
                onWindow(RecognisedWindow(phrases.filter { it.startMs >= at && it.startMs < end }, end, durationMs = length))
                at = end
            }
            return length
        } finally {
            synchronized(this) { running-- }
        }
    }

    companion object {
        /** A phrase every second of a file named [name], [lengthMs] long: "Phrase 3 of a.mp3." from 3000 to 3800 ms. */
        fun invented(name: String, lengthMs: Long): List<Phrase> =
            (0 until lengthMs / 1000).map { n -> Phrase(n * 1000, minOf(n * 1000 + 800, lengthMs), "Phrase $n of $name.") }
    }
}

/** "Is a model ready", as a test sets it. */
class FakeModelGate(@Volatile var model: ReadyModel? = READY) : ModelGate {
    override suspend fun ready(): ReadyModel? = model

    companion object {
        val READY = ReadyModel(SpeechModel("base", null), File("models/fake-base.bin"))
    }
}

/** The recordings and their parts on the phone, as a test arranges them. */
class FakeTranscriptAudio : TranscriptAudio {
    private val recordings = ConcurrentHashMap<String, RecordingInfo>()
    private val phones = ConcurrentHashMap<String, MutableStateFlow<List<AudioOnPhone?>>>()
    val places = ConcurrentHashMap<String, Int>()

    private fun phone(id: String) = phones.getOrPut(id) { MutableStateFlow(emptyList()) }

    /** Puts [info] on the shelf with [onPhone] its parts on the phone. */
    fun put(info: RecordingInfo, onPhone: List<AudioOnPhone?>) {
        recordings[info.id] = info
        phone(info.id).value = onPhone
    }

    /** Part [part] of [id] is downloaded and checked, or (null) gone. */
    fun set(id: String, part: Int, audio: AudioOnPhone?) = phone(id).update { list ->
        val n = maxOf(list.size, part + 1, recordings[id]?.parts?.size ?: 0)
        List(n) { i -> if (i == part) audio else list.getOrNull(i) }
    }

    override suspend fun recording(id: String): RecordingInfo? = recordings[id]
    override fun onPhone(id: String): Flow<List<AudioOnPhone?>> = phone(id)
    override suspend fun placePart(id: String): Int? = places[id]
}

/**
 * A stand-in for the screens' tests: each recording's progress and transcript as the test sets
 * them; [make], [cancel], [retry] and [remove] change the progress as the real queue would at
 * first (queued, out of the queue), and are recorded in [asked].
 */
class FakeTranscripts : Transcripts {
    private val progress = ConcurrentHashMap<String, MutableStateFlow<TranscriptProgress>>()
    private val texts = ConcurrentHashMap<String, MutableStateFlow<RecordingTranscript?>>()
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var listeningAt: Pair<String, Int>? = null
        private set

    private fun p(id: String) = progress.getOrPut(id) { MutableStateFlow(TranscriptProgress(id, known = true)) }
    private fun t(id: String) = texts.getOrPut(id) { MutableStateFlow(null) }

    fun set(progress: TranscriptProgress) { p(progress.recording).value = progress }
    fun set(id: String, transcript: RecordingTranscript?) { t(id).value = transcript }

    override fun status(id: String): StateFlow<TranscriptProgress> = p(id).asStateFlow()
    override fun transcript(id: String): StateFlow<RecordingTranscript?> = t(id).asStateFlow()

    override fun make(id: String, focus: Int?) {
        asked += "make $id${focus?.let { " from $it" } ?: ""}"
        p(id).update { it.copy(requested = true, whole = WholeState.Queued(Wait.TURN)) }
    }

    override fun cancel(id: String) {
        asked += "cancel $id"
        p(id).update { it.copy(requested = false, whole = if (it.percent > 0) WholeState.Partly(it.percent) else WholeState.None) }
    }

    override fun retry(id: String) { asked += "retry $id" }

    override fun remove(id: String) {
        asked += "remove $id"
        p(id).value = TranscriptProgress(id, known = true)
        t(id).value = null
    }

    override fun listening(id: String?, part: Int) { listeningAt = id?.let { it to part } }

    override fun wake() { asked += "wake" }
}
