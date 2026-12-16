// The way the work is started, kept going and stopped follows DistillPod's
// app/src/main/java/dev/distillpod/android/work/TranscriptionService.kt (GPL-3.0-only; read at
// DistillPod's main, after commit 8b204f715d3d175b49089420c0f31e17b79effee): a start that can
// overtake a stop (a generation counted at each wake), a refused foreground start tolerated with
// the queued work kept, and Android's time limit ending the session at a checkpoint. The decisions
// are here, apart from the Android service, so that they are tested on a desktop.
package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.download.MobileDataAnswer
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.NetworkDecision
import io.github.andrepaim.libretto.download.NetworkRule
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.speech.SpeechModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Starts the foreground service that calls [TranscriptWork.serve]. False when Android refused the start. */
fun interface ServiceStarter {
    fun start(): Boolean
}

/** What the work is doing, for the service's notification. */
sealed interface WorkPhase {
    data object Idle : WorkPhase

    /** The speech model is being downloaded: [bytes] of [SpeechModel.bytes]. */
    data class Model(val model: SpeechModel, val bytes: Long) : WorkPhase

    /** Recording [recording] ([title]) is being recognised; [percent] of it is made, and [progress] says per part. */
    data class Recognising(val recording: String, val title: String?, val percent: Int, val progress: TranscriptProgress? = null) : WorkPhase
}

/**
 * The work behind transcripts made on the phone: the [TranscriptRunner] of the [queue], and the
 * download of the speech model the person chose. The foreground service ([TranscriptService])
 * calls [serve], which runs the queue and downloads the model when it is wanted, and returns when
 * nothing more can be done now: the queue empty, or waiting for audio, a model, Wi-Fi, room or
 * "Try again". The service then stops itself; a later [wake] starts it again.
 *
 * - **Wake.** Each [wake] counts a generation. While [serve] runs, a wake makes it go round once
 *   more; otherwise it asks [service] to start. When Android refuses the start (an app in the
 *   background, Android 12+), the work is served in this process, without a notification, for as
 *   long as the process lives.
 * - **Android's time limit** (Android 15: six hours in a day for the service's types): [timedOut]
 *   stops serving at the last window kept, and nothing is started again until the person opens the
 *   app ([appInFront]), which also resets Android's count.
 * - **The model** is downloaded when a recording is queued, the chosen model is not on the phone,
 *   and the network allows it ([NetworkRule]: Wi-Fi, or mobile data the person allowed). The
 *   download stops when the queue empties (the partial file is kept), waits while the network
 *   does not allow it and goes on when it does, and after a failure waits for "Try again".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptWork(
    private val scope: CoroutineScope,
    private val speech: SpeechModels,
    private val settings: Settings,
    private val network: () -> NetworkAccess?,
    private val networkChanges: Flow<NetworkAccess?>,
    private val service: ServiceStarter,
    /** The folder of the transcripts (docs/formats.md section 17), for their size; null: not counted. */
    private val transcriptsDir: File? = null,
    /** A recording's title, for the notification. */
    private val titleOf: suspend (String) -> String? = { null },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val report: (String) -> Unit = {},
    /**
     * Where [serve] does its work, whatever thread calls it: the service calls it on the main
     * thread, and recognition and the windows it keeps must not run there (issue #84).
     */
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : TranscriptRunner, SpeechSetup {
    /** The queue this work runs; set once, right after it is made (it takes this work as its runner). */
    lateinit var queue: TranscriptQueue
        private set

    private val chosenGate = ChosenModelGate(speech) { settings.speechModel.value }

    /** The queue asked for a model and none was ready: what makes the chosen one wanted. */
    private val missed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The model gate the queue is given: the chosen model, when it is on the phone. */
    val gate: ModelGate = ModelGate {
        try {
            chosenGate.ready().also { missed.set(it == null) }
        } catch (e: SpeechModelFailure) {
            // The model's file could not be checked: the model step shows why.
            missed.set(true)
            throw e
        }
    }

    private val lock = Any()
    private var generation = 0L
    private var serving = false
    private var starting = false
    private var held = false

    /** The model's transfer under way, for the notification's Cancel. */
    @Volatile private var fetching: kotlinx.coroutines.Job? = null

    private val _download = MutableStateFlow<ModelDownload>(ModelDownload.None)
    override val download: StateFlow<ModelDownload> = _download.asStateFlow()
    private val _models = MutableStateFlow(speech.models.map { ModelOnPhone(it, SpeechModelState.Absent) })
    override val models: StateFlow<List<ModelOnPhone>> = _models.asStateFlow()
    override val chosen: StateFlow<SpeechModel?> = settings.speechModel.map { id -> id?.let(SpeechModel::byId) }
        .stateIn(scope, SharingStarted.Eagerly, settings.speechModel.value?.let(SpeechModel::byId))
    override val mobileData: StateFlow<Boolean> get() = settings.speechModelMobileData
    private val _bytes = MutableStateFlow<Long?>(null)
    override val transcriptBytes: StateFlow<Long?> = _bytes.asStateFlow()

    /** Whether [serve] runs now (in the service or in this process). */
    val isServing: Boolean get() = synchronized(lock) { serving }

    /** Android's time limit was reached, and the person has not opened the app since. */
    val isHeld: Boolean get() = synchronized(lock) { held }

    /** Joins [queue] to this work. Called once, by whoever made both. */
    fun attach(queue: TranscriptQueue) {
        this.queue = queue
        // The model chosen (also: the stored choice read after start), or mobile data allowed: whatever waits for it goes on.
        scope.launch {
            combine(settings.speechModel, settings.speechModelMobileData, settings.wifiOnly, ::Triple).distinctUntilChanged().collect { queue.wake() }
        }
        // While the download waits for a network that allows it, a change of network can let it go on.
        scope.launch {
            _download.flatMapLatest { if (it is ModelDownload.Waiting) networkChanges else emptyFlow() }.collect { access ->
                if (decide(access) == NetworkDecision.GO) queue.wake()
            }
        }
        refresh()
    }

    /** What the work is doing now, for the notification. */
    val phase: StateFlow<WorkPhase> by lazy {
        val recognising = queue.running.flatMapLatest { task ->
            if (task == null) flowOf(null)
            else {
                val title = titleOf(task.recording)
                queue.status(task.recording).map { WorkPhase.Recognising(task.recording, title, it.percent, it) }
            }
        }
        combine(_download, recognising) { d, r ->
            when {
                d is ModelDownload.Running -> WorkPhase.Model(d.model, d.bytes)
                r != null -> r
                else -> WorkPhase.Idle
            }
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, WorkPhase.Idle)
    }

    // --- running ----------------------------------------------------------------------------------

    override fun wake() {
        val start = synchronized(lock) {
            generation++
            if (serving || starting || held) false else true.also { starting = true }
        }
        if (!start) return
        val started = try {
            service.start()
        } catch (e: RuntimeException) {
            false
        }
        if (!started) {
            report("Transcripts: the foreground service could not start; the work goes on in this process while it lives.")
            served()
        }
    }

    /** The service could not start, or gave up before serving: the work is served in this process. */
    fun served() {
        // Still "starting" until serve begins, so that a wake meanwhile does not start another.
        synchronized(lock) { starting = true }
        scope.launch { serve() }
    }

    /**
     * Runs the queue and the model's download until nothing more can be done now, on [compute]
     * (never on the caller's thread). Returns at once when another call is serving. Cancelling it
     * (Android's time limit) stops recognition at the last window kept.
     */
    suspend fun serve() = withContext(compute) { serveHere() }

    private suspend fun serveHere() {
        synchronized(lock) {
            starting = false
            if (serving) return
            serving = true
        }
        try {
            while (true) {
                val seen = synchronized(lock) { generation }
                queue.runAll()
                modelStep()
                val done = synchronized(lock) { (generation == seen || held).also { if (it) serving = false } }
                if (done) return
            }
        } finally {
            synchronized(lock) { serving = false }
        }
    }

    /** The service reached Android's time limit: nothing starts again until [appInFront]. */
    fun timedOut() {
        synchronized(lock) { held = true }
        report("Transcripts: Android's time limit for background work was reached; they go on when Libretto is opened.")
    }

    /** The app is in front: Android's count starts again, and whatever was left goes on. */
    fun appInFront() {
        synchronized(lock) { held = false }
        refresh()
        if (::queue.isInitialized) queue.wake()
    }

    /**
     * The notification's Cancel. While the speech model downloads: the download stops, and every
     * recording that was waiting for it is cancelled (each keeps what it has; a recording already
     * made, or not waiting for the model, stays). Otherwise: the recording being made is cancelled.
     */
    fun cancelRunning() {
        if (_download.value is ModelDownload.Running || _download.value is ModelDownload.Waiting) {
            queue.waitingForModel().forEach(queue::cancel)
            // And the transfer itself, whatever waits for it (issue #94); its partial file is kept.
            fetching?.cancel()
            return
        }
        val id = queue.running.value?.recording ?: queue.next() ?: return
        queue.cancel(id)
    }

    // --- the model -------------------------------------------------------------------------------

    private fun decide(access: NetworkAccess?): NetworkDecision =
        NetworkRule.decide(access?.forDownload(settings.wifiOnly.value), if (!settings.wifiOnly.value && settings.speechModelMobileData.value) MobileDataAnswer.ALLOWED else MobileDataAnswer.DECLINED)

    /** After a run of the queue: downloads the chosen model when the queue waited for one and it is not on the phone. */
    private suspend fun modelStep() {
        val model = settings.speechModel.value?.let(SpeechModel::byId)
        if (model == null || !missed.get() || queue.waitingForModel().isEmpty()) {
            if (_download.value !is ModelDownload.Failed) _download.value = ModelDownload.None
            return
        }
        try {
            if (withContext(io) { speech.ready(model) } != null) {
                // The queue's own check failed a moment ago (a passing read error) and it waits for a
                // model: it is ready, so the queue goes on, in this same serve (issue #96).
                _download.value = ModelDownload.None
                queue.wake()
                return
            }
            val failed = _download.value as? ModelDownload.Failed
            if (failed != null && failed.model == model) return
            when (decide(network())) {
                NetworkDecision.GO -> fetch(model)
                NetworkDecision.WAIT_FOR_WIFI, NetworkDecision.ASK_MOBILE_DATA -> _download.value = ModelDownload.Waiting(model, forWifi = true)
                NetworkDecision.WAIT_FOR_NETWORK -> _download.value = ModelDownload.Waiting(model, forWifi = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The model's file could not be checked, or the download failed in a way it does not
            // name: shown as a storage failure, waiting for Try again. Never out of serve(), where
            // it would end the app (issue #78).
            report("Transcripts: the speech model ${model.id} could not be checked or downloaded (${e.javaClass.simpleName}: ${e.message}).")
            _download.value = ModelDownload.Failed(model, (e as? SpeechModelFailure)?.kind ?: SpeechModelFailure.Kind.STORAGE)
            refresh()
        }
    }

    private suspend fun fetch(model: SpeechModel) {
        val before = (speech.state(model) as? SpeechModelState.Partial)?.bytes ?: 0
        _download.value = ModelDownload.Running(model, before)
        // The network no longer allows the download (Wi-Fi gone, mobile data not allowed): it stops and waits.
        val offNetwork = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            coroutineScope {
                // Each retry of a broken connection asks the rule too: the callback below may not come (issue #90).
                val job = async(io) {
                    speech.download(model, mayGoOn = { decide(network()) == NetworkDecision.GO }) { b -> _download.value = ModelDownload.Running(model, b) }
                }
                fetching = job
                // Nothing waits for it any more (every recording that needed it cancelled, or its audio
                // deleted): stop, keeping the partial file. Followed in the queue's state, not its list (issue #94).
                val watch = launch { queue.wantsModel.first { !it }; job.cancel() }
                // A transfer would go on over whatever network comes next (a broken connection is
                // retried): it is stopped as soon as the network does not allow it (issue #79).
                val network = launch {
                    networkChanges.first { decide(it) != NetworkDecision.GO }
                    offNetwork.set(true)
                    job.cancel()
                }
                try {
                    job.await()
                } finally {
                    fetching = null
                    watch.cancel()
                    network.cancel()
                }
            }
            _download.value = ModelDownload.None
            refresh()
            queue.wake()
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            _download.value = if (offNetwork.get()) {
                ModelDownload.Waiting(model, forWifi = decide(network()) != NetworkDecision.WAIT_FOR_NETWORK)
            } else {
                ModelDownload.None
            }
            refresh()
        } catch (e: SpeechModelFailure) {
            report("Transcripts: the speech model ${model.id} could not be downloaded (${e.kind}: ${e.message}).")
            // A connection lost with the network: it waits for one, and goes on by itself.
            val now = decide(network())
            _download.value = if (e.kind == SpeechModelFailure.Kind.NETWORK && now != NetworkDecision.GO) {
                ModelDownload.Waiting(model, forWifi = now != NetworkDecision.WAIT_FOR_NETWORK)
            } else {
                ModelDownload.Failed(model, e.kind)
            }
            refresh()
        }
    }

    // --- what the screens ask ----------------------------------------------------------------------

    override fun choose(model: SpeechModel, mobileData: Boolean) {
        // Choosing again is trying again.
        if (_download.value is ModelDownload.Failed) _download.value = ModelDownload.None
        settings.setSpeechModelMobileData(mobileData)
        settings.setSpeechModel(model.id)
        if (::queue.isInitialized) queue.wake()
    }

    override fun useMobileData() {
        settings.setSpeechModelMobileData(true)
        if (::queue.isInitialized) queue.wake()
    }

    override fun retryDownload() {
        if (_download.value is ModelDownload.Failed) _download.value = ModelDownload.None
        if (::queue.isInitialized) queue.wake()
    }

    override fun delete(model: SpeechModel) {
        if (settings.speechModel.value == model.id) settings.setSpeechModel(null)
        if ((_download.value as? ModelDownload.Failed)?.model == model) _download.value = ModelDownload.None
        scope.launch {
            withContext(io) { speech.delete(model) }
            refresh()
        }
    }

    override fun refresh() {
        scope.launch {
            _models.value = withContext(io) { speech.models.map { ModelOnPhone(it, runCatching { speech.state(it) }.getOrDefault(SpeechModelState.Absent)) } }
            val dir = transcriptsDir
            // The recordings' folders: the queue's own small file is not a transcript.
            if (dir != null) _bytes.value = withContext(io) { dir.listFiles { f -> f.isDirectory }.orEmpty().sumOf { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } } }
        }
    }
}
