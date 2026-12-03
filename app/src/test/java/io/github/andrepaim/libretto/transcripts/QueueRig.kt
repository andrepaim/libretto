package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.fake.FakePartRecogniser
import io.github.andrepaim.libretto.fake.FakeModelGate
import io.github.andrepaim.libretto.fake.FakeTranscriptAudio
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import libretto.core.transcript.AudioIdentity
import java.io.File
import java.security.MessageDigest

/**
 * The transcript queue over fakes, on the test's virtual clock: [root] holds the made-up audio
 * files, the store and the queue's file. A process is a [start]; a killed app is a process left
 * where it stood and a new [start] over the same folder.
 */
class QueueRig(val root: File, private val test: TestScope, val lengthMs: Long = 4_000) {
    val audio = FakeTranscriptAudio()
    val models = FakeModelGate()
    private val scopes = ArrayList<CoroutineScope>()
    val reports: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    /** One process: its scope, store and queue. */
    inner class Process(val recogniser: FakePartRecogniser, runner: TranscriptRunner?, storeRoot: File, clock: () -> Long) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val store = TranscriptStore(storeRoot, dispatcher) { reports += it }
        val queue = TranscriptQueue(File(root, "transcripts/${TranscriptQueue.QUEUE_FILE}"), store, audio, recogniser, models, scope, dispatcher, runner, clock) { reports += it }
    }

    fun recogniser() = FakePartRecogniser(lengthOf = { lengthMs })

    fun start(
        recogniser: FakePartRecogniser = recogniser(),
        runner: TranscriptRunner? = null,
        storeRoot: File = File(root, "transcripts"),
        /** The queue's clock in milliseconds, for the pace it measures; by default a still one. */
        clock: () -> Long = { 0 },
    ) = Process(recogniser, runner, storeRoot, clock)

    fun stopAll() = scopes.forEach { it.cancel() }

    /** The made-up file of part [part] of [id], on the phone. */
    fun file(id: String, part: Int, variant: Int = 0): AudioOnPhone {
        val f = File(root, "audio/$id/$part.mp3")
        f.parentFile.mkdirs()
        val bytes = "audio of $id part $part variant $variant".toByteArray()
        f.writeBytes(bytes)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        return AudioOnPhone(f, AudioIdentity(bytes.size.toLong(), sha1))
    }

    /** Recording [id] of [parts] parts on the shelf, those in [onPhone] downloaded. */
    fun recording(id: String, parts: Int, onPhone: Set<Int> = (0 until parts).toSet(), language: String? = "English"): RecordingInfo {
        val info = RecordingInfo(
            id, "Book $id", listOf("Author"), emptyList(),
            (0 until parts).map { PartInfo("$it.mp3", "Part ${it + 1}", "https://archive.test/$id/$it.mp3", lengthMs) },
            language = language,
        )
        audio.put(info, (0 until parts).map { if (it in onPhone) file(id, it) else null })
        return info
    }
}

/** The part a request is for, from its file's name. */
val RecognitionRequest.part: Int get() = audio.nameWithoutExtension.toInt()

/** The recording a request is for, from its file's folder. */
val RecognitionRequest.recording: String get() = audio.parentFile.name
