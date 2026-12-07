package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.AudioMatch
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.QueuedRecording
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.TranscriptLanguage
import libretto.core.transcript.TranscriptQueueJson
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * The queue of transcripts to make, and the one place they are made: one part at a time, in
 * [QueueOrder]'s order, through [recogniser], kept in [store] window by window.
 *
 * **Order.** The recording being listened to comes first, then the others in the order asked
 * for; within a recording, the part being listened to, the parts after it, then the earlier ones.
 * Whenever the order changes so that another part comes before the one being recognised (the
 * listener jumps to another part or recording, or a part that comes first arrives on the phone),
 * the running part is stopped at once: what its windows delivered is kept, and it goes on from
 * there in its turn. A part that is not on the phone waits and joins when its file is checked.
 *
 * **Survives a killed app.** The queue is kept in [file] (docs/formats.md section 17), every
 * window is a checkpoint in [store], and at start the queue is read back and goes on: a part
 * half made resumes from its last window, so a kill loses at most one window.
 *
 * **Failures.** A part whose audio cannot be decoded, or that the recogniser fails on, is kept as
 * failed with its reason (in [file]) and passed over until "Try again" ([retry], [make]); the
 * other parts go on. When no model is ready, or there is no room for the transcript, nothing can
 * be made: the whole queue waits ([Wait.MODEL], [Wait.STORAGE]) until [wake] or [retry].
 *
 * **Running.** With a [runner] (the foreground service), the queue asks it to call [runAll]
 * whenever there is work; without one, it runs [runAll] in [scope] itself.
 */
class TranscriptQueue(
    private val file: File?,
    private val store: TranscriptStore,
    private val audio: TranscriptAudio,
    private val recogniser: PartRecogniser,
    private val models: ModelGate,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val runner: TranscriptRunner? = null,
    /** A monotonic clock in milliseconds, for the recogniser's [Pace]. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val report: (String) -> Unit = {},
) : Transcripts {
    private data class Known(val info: RecordingInfo?, val onPhone: List<AudioOnPhone?>)

    private data class State(
        val queued: List<QueuedRecording> = emptyList(),
        val listening: Pair<String, Int>? = null,
        val known: Map<String, Known> = emptyMap(),
        val blocked: Wait? = null,
        val running: TranscriptTask? = null,
        val runningMs: Long = 0,
        /** How fast the recogniser went in this run, with [paceModel]. */
        val pace: Pace = Pace.NONE,
        val paceModel: libretto.core.transcript.SpeechModel? = null,
    )

    private val lock = Any()
    private val state = MutableStateFlow(State())
    private var runActive = false
    private var recognition: Deferred<*>? = null
    private val watches = HashMap<String, Job>()
    private val loaded = CompletableDeferred<Unit>()
    private val runLock = Mutex()
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    /** A state of the queue to write, numbered in the order of the changes (under [lock]). */
    internal data class Snapshot(val revision: Long, val queued: List<QueuedRecording>)

    /** The last revision handed to the writer; under [lock]. */
    private var revision = 0L
    private val pendingSave = AtomicReference<Snapshot?>(null)
    private val saveLock = Mutex()

    /** The revision now in [file]; only the writer, under [saveLock], raises it. Never goes back. */
    private val _savedRevision = MutableStateFlow(0L)
    internal val savedRevision: StateFlow<Long> = _savedRevision

    /** The revision of the newest queue handed to the writer: [savedRevision] reaches it once that is in the file. */
    internal fun handedRevision(): Long = synchronized(lock) { revision }

    /** The part being recognised now, or null. */
    val running: StateFlow<TranscriptTask?> = MutableStateFlow<TranscriptTask?>(null).also { out ->
        scope.launch { state.collect { out.value = it.running } }
    }

    /** The recordings in the queue, in the order asked for. */
    val queued: StateFlow<List<String>> = MutableStateFlow<List<String>>(emptyList()).also { out ->
        scope.launch { state.collect { s -> out.value = s.queued.map { it.id } } }
    }

    /**
     * The queue's file was there but could not be read at start (under [lock]): nothing is written
     * over it until it has been read ([reread]), and what was asked meanwhile is added to it (issue #85).
     */
    private var unread = false

    /** Recordings cancelled or removed while the file was [unread]: not taken back from it. Under [lock]. */
    private val dropped = HashSet<String>()

    init {
        scope.launch {
            val stored = withContext(io) { read() } ?: emptyList<QueuedRecording>().also { synchronized(lock) { unread = true } }
            change { s ->
                // The part being listened to, when it was heard before the file was read.
                val listened = stored.map { r -> s.listening?.takeIf { it.first == r.id }?.let { r.copy(focus = it.second) } ?: r }
                s.copy(queued = (listened + s.queued).distinctBy { it.id })
            }
            loaded.complete(Unit)
            for (r in stored) watch(r.id)
        }
        if (runner == null) scope.launch {
            for (u in trigger) {
                try {
                    runAll()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Making transcripts stopped (${e.javaClass.simpleName}: ${e.message}); it goes on at the next change.")
                }
            }
        }
    }

    // --- what the screens ask -------------------------------------------------------------

    override fun make(id: String, focus: Int?) {
        scope.launch {
            loaded.await()
            val listen = state.value.listening
            val f = focus ?: listen?.takeIf { it.first == id }?.second ?: audio.placePart(id) ?: 0
            if (store.cached(id) != null) store.load(id) // tries again what could not be read
            synchronized(lock) { dropped -= id }
            change(persist = true) { s ->
                val had = s.queued.firstOrNull { it.id == id }
                val q = if (had == null) s.queued + QueuedRecording(id, f)
                else s.queued.map { if (it.id == id) it.copy(focus = focus ?: it.focus, failed = emptyMap()) else it }
                s.copy(queued = q, blocked = null)
            }
            watch(id)
        }
    }

    override fun cancel(id: String) {
        scope.launch {
            loaded.await()
            synchronized(lock) { if (unread) dropped += id }
            change(persist = true) { s -> s.copy(queued = s.queued.filterNot { it.id == id }) }
            unwatch(id)
        }
    }

    override fun retry(id: String) {
        scope.launch {
            loaded.await()
            // A transcript that could not be read is tried again before anything is made.
            store.load(id)
            change(persist = true) { s -> s.copy(queued = s.queued.map { if (it.id == id) it.copy(failed = emptyMap()) else it }, blocked = null) }
        }
    }

    override fun remove(id: String) {
        scope.launch {
            loaded.await()
            synchronized(lock) { if (unread) dropped += id }
            change(persist = true) { s -> s.copy(queued = s.queued.filterNot { it.id == id }) }
            unwatch(id)
            // A window under way is not written once the recording has left the queue ([wanted]),
            // and the store's lock lets a write already started end before the files go.
            store.remove(id)
        }
    }

    override fun listening(id: String?, part: Int) {
        change(persist = true) { s ->
            val q = if (id == null) s.queued else s.queued.map { if (it.id == id && it.focus != part) it.copy(focus = part) else it }
            s.copy(listening = id?.let { it to part }, queued = q)
        }
    }

    override fun wake() {
        change { it.copy(blocked = null) }
        if (synchronized(lock) { unread }) reread()
    }

    private val statuses = ConcurrentHashMap<String, StateFlow<TranscriptProgress>>()
    private val transcripts = ConcurrentHashMap<String, StateFlow<RecordingTranscript?>>()

    override fun status(id: String): StateFlow<TranscriptProgress> = statuses.getOrPut(id) {
        flow {
            val first = audio.recording(id)
            emitAll(
                combine(store.observe(id), audio.onPhone(id), state, store.unread(id)) { found, phone, s, unread ->
                    // Watched before it was on the shelf (the book page): once queued, what the queue knows of it.
                    val (info, onPhone) = latest(id, first, phone, s)
                    val t = info?.let { usable(id, it, found, onPhone) }
                    val running = s.running?.takeIf { it.recording == id }?.let { it.part to s.runningMs }
                    val listening = s.listening?.takeIf { it.first == id }?.second
                    TranscriptProgress.of(id, info, t, onPhone, s.queued.firstOrNull { it.id == id }, running, s.blocked, listening, s.pace, unread::contains)
                },
            )
        }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(5_000), TranscriptProgress(id))
    }

    override fun transcript(id: String): StateFlow<RecordingTranscript?> = transcripts.getOrPut(id) {
        flow {
            val first = audio.recording(id)
            emitAll(
                combine(store.observe(id), audio.onPhone(id), state) { found, phone, s ->
                    val (info, onPhone) = latest(id, first, phone, s)
                    info?.let { usable(id, it, found, onPhone) }
                }.distinctUntilChanged(),
            )
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
    }

    /**
     * Recording [id] and its parts on the phone: as read when the flow began ([first], [phone]),
     * or, when it was not on the shelf then, as the queue knows them since it was queued.
     */
    private fun latest(id: String, first: RecordingInfo?, phone: List<AudioOnPhone?>, s: State): Pair<RecordingInfo?, List<AudioOnPhone?>> {
        if (first != null) return first to phone
        val k = s.known[id] ?: return null to phone
        return k.info to k.onPhone
    }

    private fun usable(id: String, info: RecordingInfo, found: List<PartTranscript>, onPhone: List<AudioOnPhone?>) =
        RecordingTranscript.of(id, info.parts.size, found) { i -> onPhone.getOrNull(i)?.identity ?: info.parts.getOrNull(i)?.let(::catalogIdentity) }

    // --- running ---------------------------------------------------------------------------

    /**
     * Recognises the queued parts, one at a time, until none can run now (all done, failed, or
     * waiting for a download, a model or room). The runner calls it; it may be called again at
     * any time, and calls wait for each other.
     */
    suspend fun runAll() {
        loaded.await()
        runLock.withLock {
            // A run cancelled part-way (the service stopped) must not leave the queue thinking one
            // is under way: the next change asks the runner again.
            try {
                runLocked()
            } finally {
                synchronized(lock) { runActive = false }
            }
        }
    }

    private suspend fun runLocked() {
        // Each run measures its own pace: the phone may be slower or faster than last time.
        // (Not through change: nothing else changes, and nothing is to be woken.)
        synchronized(lock) { state.value = state.value.copy(pace = Pace.NONE, paceModel = null) }
        run {
            while (true) {
                val task = synchronized(lock) {
                    val s = state.value
                    (if (s.blocked == null) pick(s) else null).also { runActive = it != null }
                } ?: return
                val model = try {
                    models.ready()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (model == null) {
                    change { it.copy(blocked = Wait.MODEL) }
                    continue
                }
                runPart(task, model)
            }
        }
    }

    private suspend fun runPart(task: TranscriptTask, model: ReadyModel) {
        val known = state.value.known[task.recording] ?: return
        val info = audio.recording(task.recording) ?: known.info ?: return
        val onPhone = known.onPhone.getOrNull(task.part)?.takeIf { it.recognisable } ?: return
        val part = info.parts.getOrNull(task.part)
        if (part == null) {
            fail(task, FailReason.RECOGNISER, "The recording has no part ${task.part + 1} any more.", null)
            return
        }
        val language = TranscriptLanguage.code(info.language)
        fun wanted() = state.value.queued.any { it.id == task.recording }
        try {
            val before = store.get(task.recording, task.part)
            if (before != null && before.complete && before.audio.compare(onPhone.identity) != AudioMatch.DIFFERENT) return
            val resumable = before?.takeIf {
                it.audio.compare(onPhone.identity) != AudioMatch.DIFFERENT && it.model == model.model && it.language == language
            }
            var current = resumable ?: PartTranscript.begin(task.recording, task.part, part.name, onPhone.identity, model.model, language)
            // Over a transcript of other audio, another model or another language, the part starts again.
            if (resumable == null && !store.write(current, ::wanted)) return
            change { it.copy(running = task, runningMs = current.throughMs) }
            // The pace counts from one window to the next: the first of each recognition also loads the model.
            var mark: Pair<Long, Long>? = null
            supervisorScope {
                val job = async {
                    recogniser.recognise(
                        RecognitionRequest(onPhone.file, model, language, current.throughMs),
                        onWindow = { w ->
                            val next = current.withWindow(w.phrases, w.throughMs, w.durationMs, w.detectedLanguage)
                            withContext(NonCancellable) { store.write(next, ::wanted) }
                            val now = clock()
                            val last = mark
                            if (last != null) measured(model, w.throughMs - last.second, now - last.first)
                            mark = now to w.throughMs
                            current = next
                            progress(task, next.throughMs)
                        },
                        onProgress = { ms -> progress(task, ms) },
                    )
                }
                synchronized(lock) { recognition = job }
                // The order may have changed while the recognition was being started.
                if (pick(state.value) != task) job.cancel()
                val length = job.await()
                withContext(NonCancellable) { store.write(current.finished(length), ::wanted) }
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            // Stopped because another part comes first, or the recording was cancelled: what was delivered stays.
        } catch (e: RecognitionFailure) {
            when (e.kind) {
                RecognitionFailure.Kind.NO_MODEL -> change { it.copy(blocked = Wait.MODEL) }
                RecognitionFailure.Kind.NO_STORAGE -> change { it.copy(blocked = Wait.STORAGE) }
                RecognitionFailure.Kind.DAMAGED_AUDIO -> fail(task, FailReason.DAMAGED_AUDIO, e.message ?: "The audio cannot be decoded.", onPhone)
                RecognitionFailure.Kind.RECOGNISER -> fail(task, FailReason.RECOGNISER, e.message ?: "The recogniser failed.", onPhone)
            }
        } catch (e: IOException) {
            report("A transcript of ${task.recording} could not be kept (${e.message}).")
            change { it.copy(blocked = Wait.STORAGE) }
        } catch (e: Exception) {
            fail(task, FailReason.RECOGNISER, e.message ?: e.javaClass.simpleName, onPhone)
        } finally {
            synchronized(lock) { recognition = null }
            change { if (it.running == task) it.copy(running = null, runningMs = 0) else it }
        }
    }

    /** [audio] milliseconds heard in [work] by [model]: added to this run's pace, which starts again for another model. */
    private fun measured(model: ReadyModel, audio: Long, work: Long) = change { s ->
        val base = if (s.paceModel == model.model) s.pace else Pace.NONE
        s.copy(pace = base.plus(audio, work), paceModel = model.model)
    }

    private fun progress(task: TranscriptTask, ms: Long) =change { if (it.running == task && ms > it.runningMs) it.copy(runningMs = ms) else it }

    /** Part [task] failed. When its file has gone meanwhile (the audio deleted), it is not a failure: it waits for the file. */
    private fun fail(task: TranscriptTask, reason: FailReason, message: String, onPhone: AudioOnPhone?) {
        if (onPhone != null && !onPhone.file.isFile) {
            // Until the library says so, the part is taken as gone, so it is not tried again at once.
            change { s ->
                val k = s.known[task.recording] ?: return@change s
                s.copy(known = s.known + (task.recording to k.copy(onPhone = k.onPhone.mapIndexed { i, a -> if (i == task.part) null else a })))
            }
            return
        }
        change(persist = true) { s ->
            s.copy(queued = s.queued.map { if (it.id == task.recording) it.copy(failed = it.failed + (task.part to PartFailure(reason, message))) else it })
        }
    }

    /**
     * The queued recordings that have a part to make now, were a model ready: on the phone, not
     * made, not failed. A recording already made (kept queued for audio that may come later) is
     * not one of them. What the speech model's download is for.
     */
    fun waitingForModel(): List<String> = synchronized(lock) {
        val s = state.value
        s.queued.filter { r -> pick(s.copy(queued = listOf(r))) != null }.map { it.id }
    }

    /**
     * Whether [waitingForModel] has any recording, now and at every change of the queue: also when
     * only the audio on the phone changed (issue #94).
     */
    val wantsModel: kotlinx.coroutines.flow.Flow<Boolean> =
        state.map { s -> s.queued.any { r -> pick(s.copy(queued = listOf(r))) != null } }.distinctUntilChanged()

    /** The recording whose part is made next (or now), or null when none can be. */
    fun next(): String? = synchronized(lock) { state.value.let { s -> s.running?.recording ?: pick(s)?.recording } }

    /** The next task in [s], from what is known of the queued recordings. */
    private fun pick(s: State): TranscriptTask? =
        QueueOrder.next(s.queued, s.listening?.first, { id -> s.known[id]?.info?.parts?.size }) { r, p ->
            val onPhone = s.known[r.id]?.onPhone?.getOrNull(p)?.takeIf { it.recognisable } ?: return@next false
            // A part whose transcript is on the phone but could not be read is not made again ("Try again" reads it).
            if (store.isUnreadable(r.id, p)) return@next false
            val t = store.cached(r.id)?.get(p)
            !(t != null && t.complete && t.audio.compare(onPhone.identity) != AudioMatch.DIFFERENT)
        }

    /**
     * Applies [transform] to the state; then wakes the runner when something can run and no run
     * is under way, and stops the running part when another comes first.
     */
    private fun change(persist: Boolean = false, transform: (State) -> State) {
        var wake = false
        var stop: Deferred<*>? = null
        var write = false
        var again = false
        synchronized(lock) {
            val before = state.value
            val n = transform(before)
            state.value = n
            val head = pick(n)
            if (!runActive && n.blocked == null && head != null) wake = true
            if (n.running != null && head != n.running) stop = recognition
            // Handed to the writer under the lock, so in the order of the changes: the writer
            // always ends with the newest (issue #74).
            if (persist && n.queued != before.queued && loaded.isCompleted && file != null) {
                // Never over a file that could not be read: it is read first, and this change joins it (issue #85).
                if (unread) again = true
                else {
                    pendingSave.set(Snapshot(++revision, n.queued))
                    write = true
                }
            }
        }
        if (write) save()
        if (again) reread()
        stop?.cancel()
        if (wake) {
            val r = runner
            if (r != null) r.wake() else trigger.trySend(Unit)
        }
    }

    // --- following the audio of the queued recordings -------------------------------------------

    private fun watch(id: String) {
        val job = synchronized(lock) {
            if (watches[id]?.isActive == true) return
            scope.launch(start = CoroutineStart.LAZY) {
                store.load(id)
                val info = audio.recording(id)
                audio.onPhone(id).collect { onPhone ->
                    change { s -> if (s.queued.none { it.id == id }) s else s.copy(known = s.known + (id to Known(info, onPhone))) }
                }
            }.also { watches[id] = it }
        }
        job.start()
    }

    private fun unwatch(id: String) {
        synchronized(lock) { watches.remove(id) }?.cancel()
        change { s -> s.copy(known = s.known - id) }
    }

    // --- the queue's file ------------------------------------------------------------------------

    /** The queue in [file]: empty when there is none or it was refused; null when it is there but could not be read. */
    private fun read(): List<QueuedRecording>? {
        val f = file ?: return emptyList()
        if (!f.exists()) return emptyList()
        val text = try {
            f.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            report("The queue of transcripts could not be read (${e.message}); it is kept, and read again before anything is saved.")
            return null
        }
        return when (val d = TranscriptQueueJson.decode(text)) {
            is TranscriptQueueJson.Decoded.Ok -> d.recordings
            is TranscriptQueueJson.Decoded.Refused -> {
                runCatching { Files.move(f.toPath(), File(f.path + ".refused").toPath(), StandardCopyOption.REPLACE_EXISTING) }
                report("The queue of transcripts could not be used: ${d.message} It starts empty.")
                emptyList()
            }
        }
    }

    /**
     * Reads the queue's file again when it could not be read at start; once it can, its recordings
     * join the queue (before those asked for since, which win where both have one; not those
     * cancelled or removed meanwhile), and the queue is saved again.
     */
    private fun reread() {
        scope.launch(io) {
            saveLock.withLock {
                if (!synchronized(lock) { unread }) return@withLock
                val stored = read() ?: return@withLock
                val gone = synchronized(lock) {
                    unread = false
                    dropped.toSet().also { dropped.clear() }
                }
                val kept = stored.filterNot { it.id in gone }
                change { s ->
                    val now = s.queued.associateBy { it.id }
                    val listened = kept.map { r -> s.listening?.takeIf { it.first == r.id }?.let { r.copy(focus = it.second) } ?: r }
                    val ids = kept.map { it.id }.toSet()
                    s.copy(queued = listened.map { now[it.id] ?: it } + s.queued.filterNot { it.id in ids })
                }
                // Saved even when nothing changed in memory: the changes made meanwhile were not.
                synchronized(lock) { pendingSave.set(Snapshot(++revision, state.value.queued)) }
                save()
                for (r in kept) watch(r.id)
            }
        }
    }

    /** Writes the newest queue handed over in [pendingSave], if no writer has taken it yet. */
    private fun save() {
        val f = file ?: return
        scope.launch(io) {
            saveLock.withLock {
                val latest = pendingSave.getAndSet(null) ?: return@withLock
                write(f, latest)
            }
        }
    }

    /**
     * Writes [s] to [f] unless a newer revision is already there: an older queue is never written
     * after a newer one, whatever order writers come in (issue #74). Called under [saveLock].
     */
    internal fun write(f: File, s: Snapshot) {
        if (s.revision <= _savedRevision.value) return
        try {
            TranscriptStore.writeAtomically(f, TranscriptQueueJson.encode(s.queued))
            _savedRevision.value = s.revision
        } catch (e: IOException) {
            report("The queue of transcripts could not be saved (${e.message}); it is kept until the app closes.")
        }
    }

    companion object {
        /** The folder under the app's files, docs/formats.md section 17. */
        const val DIR = "transcripts"
        const val QUEUE_FILE = "queue.json"

        /**
         * The app's queue: its files under [filesDir]`/transcripts/`, the audio of [library].
         * One per process, beside the library ([io.github.andrepaim.libretto.recordings.AppLibrary]),
         * since the service that runs it may start in a fresh process. [scope] should not be the
         * main thread's: the recogniser's callbacks and the store's bookkeeping run in it.
         */
        fun forApp(
            filesDir: File,
            library: io.github.andrepaim.libretto.recordings.RecordingLibrary,
            recogniser: PartRecogniser,
            models: ModelGate,
            scope: CoroutineScope,
            runner: TranscriptRunner?,
            report: (String) -> Unit,
        ): TranscriptQueue {
            val root = File(filesDir, DIR)
            return TranscriptQueue(File(root, QUEUE_FILE), TranscriptStore(root, Dispatchers.IO, report), LibraryAudio.of(library), recogniser, models, scope, Dispatchers.IO, runner, report = report)
        }

        /** What the catalog says of a part's audio, for a part not on the phone (streamed). */
        fun catalogIdentity(p: PartInfo) = AudioIdentity(p.sizeBytes, p.sha1)
    }
}
