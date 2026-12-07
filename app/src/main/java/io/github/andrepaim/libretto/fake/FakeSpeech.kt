package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.speech.Recogniser
import io.github.andrepaim.libretto.speech.SpeechDone
import io.github.andrepaim.libretto.speech.SpeechFailure
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.speech.SpeechModels
import io.github.andrepaim.libretto.speech.SpeechPhrase
import io.github.andrepaim.libretto.speech.SpeechProgress
import io.github.andrepaim.libretto.speech.SpeechRequest
import io.github.andrepaim.libretto.speech.SpeechWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Collections

/**
 * A recogniser with no native code and no audio: each file "holds" the phrases [script] gives for
 * it (by default [scripted], a phrase every [phraseMs] over [durationMs]), and they are given in
 * windows of [windowMs], from the request's start, [windowDelayMs] apart, exactly as the real
 * [Recogniser]'s contract says: each phrase once, in the window it starts in, windows chained by
 * their ends, the last marked. With [failure] it throws that kind of [SpeechFailure] after
 * [failAfterWindows] windows. Like the real one it runs one recognition at a time. [requests]
 * records each request. The properties may be changed between requests.
 */
class FakeRecogniser(
    @Volatile var durationMs: Long = 600_000,
    @Volatile var phraseMs: Long = 4_000,
    @Volatile var windowMs: Long = 120_000,
    @Volatile var windowDelayMs: Long = 0,
    @Volatile var failure: SpeechFailure.Kind? = null,
    @Volatile var failAfterWindows: Int = 0,
) : Recogniser {
    val requests: MutableList<SpeechRequest> = Collections.synchronizedList(mutableListOf())

    /** The phrases a file holds; null means [scripted] over [durationMs]. */
    @Volatile var script: ((File) -> List<SpeechPhrase>)? = null

    private val turn = Mutex()

    /** A phrase every [phraseMs], each a little shorter, numbered: "Phrase 1.", "Phrase 2."… */
    fun scripted(): List<SpeechPhrase> {
        val step = phraseMs.coerceAtLeast(2)
        return (0 until durationMs / step).map { i -> SpeechPhrase(i * step, i * step + step * 3 / 4, "Phrase ${i + 1}.") }
    }

    override suspend fun recognise(
        request: SpeechRequest,
        onProgress: (SpeechProgress) -> Unit,
        onWindow: suspend (SpeechWindow) -> Unit,
    ): SpeechDone = turn.withLock {
        requests += request
        val all = script?.invoke(request.audio) ?: scripted()
        val end = durationMs
        var start = request.startMs.coerceAtMost(end)
        var windows = 0
        var phrases = 0
        onProgress(SpeechProgress(start, end))
        var done: SpeechDone? = null
        while (done == null) {
            if (windowDelayMs > 0) delay(windowDelayMs)
            val kind = failure
            if (kind != null && windows >= failAfterWindows) throw SpeechFailure(kind, "the fake recogniser was told to fail")
            val from = start
            val next = minOf(from + windowMs, end)
            val window = all.filter { it.startMs >= from && it.startMs < next }.map { it.copy(endMs = minOf(it.endMs, next)) }
            windows++
            phrases += window.size
            onWindow(SpeechWindow(from, next, window, last = next >= end, durationMs = end))
            onProgress(SpeechProgress(next, end))
            if (next >= end) done = SpeechDone(request.startMs, end, windows, phrases, 0) else start = next
        }
        done
    }
}

/**
 * Models kept in memory: [present] says which are on the "phone" (all files under [dir], which is
 * never written unless a test asks for a file). A download goes up by [stepBytes] with
 * [stepDelayMs] between steps, and fails with [failure] if one is set; a partial download
 * survives a cancellation, as the real one's does. [downloads] records each download asked for.
 */
class FakeSpeechModels(
    private val dir: File = File("/fake/speech/models"),
    @Volatile var stepBytes: Long = 10_000_000,
    @Volatile var stepDelayMs: Long = 0,
    @Volatile var failure: SpeechModelFailure.Kind? = null,
) : SpeechModels {
    val present: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val damaged: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val partial: MutableMap<String, Long> = Collections.synchronizedMap(mutableMapOf())
    val downloads: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun file(model: SpeechModel): File = File(dir, model.fileName)

    override suspend fun state(model: SpeechModel): SpeechModelState = when {
        model.id in damaged -> SpeechModelState.Damaged("the fake was told it is damaged")
        model.id in present -> SpeechModelState.Present(file(model))
        (partial[model.id] ?: 0) > 0 -> SpeechModelState.Partial(partial.getValue(model.id))
        else -> SpeechModelState.Absent
    }

    override suspend fun download(model: SpeechModel, mayGoOn: () -> Boolean, progress: (Long) -> Unit): File {
        downloads += model.id
        if (model.id in present && model.id !in damaged) return file(model)
        damaged -= model.id
        var bytes = partial[model.id] ?: 0
        while (bytes < model.bytes) {
            if (stepDelayMs > 0) delay(stepDelayMs)
            failure?.let { throw SpeechModelFailure(it, "the fake download was told to fail") }
            // Each step stands for a connection that may break and be tried again: the real retry asks first.
            if (!mayGoOn()) throw SpeechModelFailure(SpeechModelFailure.Kind.NETWORK, "the fake download's network may not be used now")
            bytes = minOf(model.bytes, bytes + stepBytes)
            partial[model.id] = bytes
            progress(bytes)
        }
        partial -= model.id
        present += model.id
        return file(model)
    }

    override suspend fun takeIn(model: SpeechModel, source: File, progress: (Long) -> Unit): File {
        failure?.let { throw SpeechModelFailure(it, "the fake take-in was told to fail") }
        progress(model.bytes)
        damaged -= model.id
        present += model.id
        return file(model)
    }

    override suspend fun delete(model: SpeechModel) {
        present -= model.id
        damaged -= model.id
        partial -= model.id
    }
}
