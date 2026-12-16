package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.WaitReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.LocalFile
import libretto.core.PackFit
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** What runs a download when the app is not in front: WorkManager in the app, nothing in the JVM tests. */
interface Background {
    /** Arranges for [AudioDownloads.run] to be called, now or once the network allows; keeps one already arranged. */
    fun schedule(unmeteredOnly: Boolean)

    /** Stops the arranged or running download. Its partial file is kept. */
    fun cancel()

    /** Whether a download is arranged or running, as the runner knows it, also across a restart of the app. */
    val pending: Flow<Boolean> get() = emptyFlow()
}

/** The download package's name for the seam's [PartStatus]. */
typealias FileState = PartStatus

data class FileDownload(
    val index: Int,
    val name: String,
    val sizeBytes: Long,
    val bytesOnPhone: Long,
    val state: FileState,
    val failure: DownloadFailure? = null,
)

/** Everything the book page and the player can know about the book's audio; [toState] is the seam's summary. */
data class BookDownload(
    val files: List<FileDownload> = emptyList(),
    /** True until the files on the phone have been looked at once. */
    val checking: Boolean = true,
    /** Handed to [Background] and not running yet (waiting for a network, or for Android to start it). */
    val queued: Boolean = false,
    val running: Boolean = false,
    /** The failure that ended the last run, or the first part that failed in it. */
    val failure: DownloadFailure? = null,
    /** Why this book's audio cannot be downloaded at all (no book, no list, or a pack for other audio). */
    val refusal: DownloadProblem? = null,
    /** What the network rule decided at the last start, when it kept the download from going ahead now. */
    val network: NetworkDecision? = null,
    /** The phone's network as last reported ([SystemNetwork.changes]); null when not known or none. */
    val currentNetwork: NetworkAccess? = null,
    /** Whether mobile data is allowed for this book (confirm 13); until then a background download keeps to Wi-Fi. */
    val mobileAllowed: Boolean = false,
    /** `Fit.recording` over the files on the phone; null until known or when refused. */
    val fit: PackFit.Verdict? = null,
    /** The linked files: downloaded and verified. */
    val linked: Set<Int> = emptySet(),
    /** Per part, in listening order: the checksum and size of the finished file on the phone, or null. */
    val onPhone: List<LocalFile?> = emptyList(),
) {
    /** The sizes known: a part whose size the catalog does not give counts once it is on the phone (0 until then). */
    val bytesTotal: Long get() = files.sumOf { it.sizeBytes }
    val filesDone: Int get() = files.count { it.state == FileState.VERIFIED }

    /** What is on the phone of the parts: a partial part counts up to its size, or all of it when its size is not known. */
    val bytesDone: Long get() = files.sumOf {
        when (it.state) {
            FileState.VERIFIED -> it.sizeBytes
            FileState.DOWNLOADING, FileState.PARTLY, FileState.FAILED -> if (it.sizeBytes > 0) it.bytesOnPhone.coerceAtMost(it.sizeBytes) else it.bytesOnPhone
            else -> 0
        }
    }
    val allVerified: Boolean get() = files.isNotEmpty() && files.all { it.state == FileState.VERIFIED }

    /** The bytes of this recording on the phone: finished files, checked or not, and partial ones. */
    val bytesOnPhone: Long get() = files.sumOf { it.bytesOnPhone }

    /** What stopped the download, as the screens word it: the last run's failure, or parts changed on the phone. */
    val problem: DownloadProblem?
        get() {
            val f = failure
            if (f != null) {
                val same = files.filter { it.failure != null && it.failure.javaClass == f.javaClass }.map { it.index }
                return f.toProblem(same.ifEmpty { listOf(f.index) })
            }
            val changed = files.filter { it.state == FileState.CHANGED }.map { it.index }
            return if (changed.isEmpty()) null else DownloadProblem.ChangedOnPhone(changed)
        }

    /** Each part in the seam's terms. */
    val parts: List<PartDownload>
        get() = files.map { PartDownload(it.index, it.sizeBytes, it.bytesOnPhone, it.state, it.failure?.toProblem(listOf(it.index))) }

    fun toState(): DownloadState {
        if (checking) return DownloadState.Checking
        refusal?.let { return DownloadState.Failed(it) }
        val done = filesDone
        val count = files.size
        return when {
            running -> DownloadState.Downloading(done, count, bytesDone, bytesTotal)
            allVerified -> DownloadState.Downloaded
            queued -> DownloadState.Waiting(waitReason(), done, count, bytesDone, bytesTotal)
            network == NetworkDecision.ASK_MOBILE_DATA -> DownloadState.AskMobileData(bytesTotal - bytesDone, done, count)
            done > 0 || bytesDone > 0 -> DownloadState.Partly(done, count, bytesDone, bytesTotal, problem)
            else -> problem?.let { DownloadState.Failed(it) } ?: DownloadState.NotDownloaded
        }
    }

    /** Why work handed to the background runner has not started: what the rule said, else the network now. */
    private fun waitReason(): WaitReason {
        when (network) {
            NetworkDecision.WAIT_FOR_WIFI -> return WaitReason.WIFI
            NetworkDecision.WAIT_FOR_NETWORK -> return WaitReason.NETWORK
            else -> Unit
        }
        val now = currentNetwork ?: return WaitReason.STARTING
        return when {
            now.blocked -> WaitReason.NETWORK
            now.metered && !mobileAllowed -> WaitReason.WIFI
            else -> WaitReason.STARTING
        }
    }
}

/** The failure as the seam's [DownloadProblem], for [parts]. */
fun DownloadFailure.toProblem(parts: List<Int>): DownloadProblem = when (this) {
    is DownloadFailure.NotTheAudio -> DownloadProblem.NotTheAudio(
        parts,
        when (fit) {
            is libretto.core.FileFit.SizeDiffers -> DownloadProblem.Mismatch.SIZE
            is libretto.core.FileFit.ChecksumDiffers -> DownloadProblem.Mismatch.CHECKSUM
            else -> DownloadProblem.Mismatch.NOT_IN_PACK
        },
    )
    is DownloadFailure.Network -> DownloadProblem.Connection(parts)
    is DownloadFailure.Unavailable -> DownloadProblem.ArchiveAnswered(parts, code)
    is DownloadFailure.ArchiveBusy -> DownloadProblem.ArchiveBusy(parts, retryAfterMs)
    is DownloadFailure.Storage -> if (noSpace) DownloadProblem.NoSpace(parts, neededBytes) else DownloadProblem.CannotSave(parts, cause?.message)
}

/**
 * How a run ended, for the background runner: [RETRY] when only the network stood in the way;
 * [WAITING] when the phone moved to mobile data, which this recording may not use: it stays queued
 * for Wi-Fi, and the recordings that may go on.
 */
enum class RunOutcome { DONE, RETRY, FAILED, WAITING }

/**
 * The real [Downloads] of one recording: its files, one at a time and in order, each verified
 * against its [DownloadTarget] (the pack for a prepared recording, what the catalog knows for an
 * audio-only one), into [store]. Several recordings each have their own, and a [DownloadQueue]
 * runs them one after another. [detail] says per file what is on the phone and why something failed;
 * [state] is the same in the seam's terms.
 *
 * At construction it reads [source] and looks at the files on the phone (without downloading or
 * re-reading verified files). [start] applies the network rule and hands the work to [background]
 * (WorkManager in the app), or runs it in [scope] when there is none. The work itself is [run].
 */
class AudioDownloads(
    private val source: suspend () -> RecordingSource,
    private val store: AudioStore,
    private val transfer: FileTransfer,
    private val network: () -> NetworkAccess?,
    private val answers: MobileDataAnswers,
    private val scope: CoroutineScope,
    private val background: Background? = null,
    /** The phone's network as it changes ([SystemNetwork.changes]), so a blocked network or a wait for Wi-Fi is shown. */
    private val networkChanges: Flow<NetworkAccess?> = emptyFlow(),
    private val settings: io.github.andrepaim.libretto.data.Settings? = null,
) : Downloads {
    private val _detail = MutableStateFlow(BookDownload())
    val detail: StateFlow<BookDownload> = _detail.asStateFlow()
    private val _state = MutableStateFlow<DownloadState>(BookDownload().toState()) // Checking, until the phone has been looked at
    override val state: StateFlow<DownloadState> = _state.asStateFlow()
    private val _onPhone = MutableStateFlow<List<LocalFile?>>(emptyList())
    override val onPhone: StateFlow<List<LocalFile?>> = _onPhone.asStateFlow()
    private val _parts = MutableStateFlow<List<PartDownload>>(emptyList())
    override val parts: StateFlow<List<PartDownload>> = _parts.asStateFlow()

    private val initialized = CompletableDeferred<Unit>()
    @Volatile private var known: RecordingSource? = null
    private val runLock = Mutex()
    private val answering = Mutex()

    /** The mobile-data answers given, in order, for one coroutine on an IO thread to store ([answerMobileData]). */
    private val answersGiven = kotlinx.coroutines.channels.Channel<Boolean>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val failures = ConcurrentHashMap<Int, DownloadFailure>()
    @Volatile private var inProcess: Job? = null

    /** Declared before init: the coroutines started there publish at once. */
    private val publishing = Any()

    init {
        scope.launch(Dispatchers.IO) {
            settings?.loaded?.first { it }
            val s = try {
                source()
            } catch (e: Exception) {
                RecordingSource.Unavailable(DownloadProblem.NoList(e.message))
            }
            // The stored answer is read here, off the main thread.
            val allowed = s is RecordingSource.Ready && answers[s.target.recording] == MobileDataAnswer.ALLOWED
            known = s
            initialized.complete(Unit)
            val look = look()
            publish { it.with(look).copy(mobileAllowed = allowed) }
        }
        scope.launch(Dispatchers.IO) {
            for (allow in answersGiven) {
                try {
                    answer(allow)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not stored, and so not used: the answer on the phone stays the one in force.
                }
            }
        }
        if (settings != null) scope.launch(Dispatchers.IO) {
            settings.loaded.first { it }
            initialized.await()
            settings.wifiOnly.collect { wifi ->
                val state = _detail.value
                if (wifi && state.network == NetworkDecision.ASK_MOBILE_DATA) decideAndGo()
                if (!wifi && state.queued && state.network == NetworkDecision.WAIT_FOR_WIFI &&
                    ready()?.let { answers[it.target.recording] } == MobileDataAnswer.ALLOWED) decided(true)
            }
        }
        background?.let { bg ->
            scope.launch { bg.pending.collect { pending -> publish { it.copy(queued = pending && !it.running) } } }
        }
        scope.launch {
            networkChanges.collect { access ->
                publish { it.copy(currentNetwork = access) }
                // Asked about mobile data, and now on Wi-Fi: no need to ask any more.
                if (access != null && !access.blocked && !access.metered && _detail.value.network == NetworkDecision.ASK_MOBILE_DATA) {
                    publish { it.copy(network = null) }
                    decideAndGo()
                }
            }
        }
    }

    /** The parts come from [source], which also has their addresses; [files] is not needed. */
    override fun start(files: List<AudioFile>) {
        if (_detail.value.checking) {
            scope.launch {
                _detail.first { !it.checking }
                decideAndGo()
            }
        } else {
            decideAndGo()
        }
    }

    /**
     * The answer to the mobile-data question ([NetworkDecision.ASK_MOBILE_DATA]); kept for the book.
     * The same answer lets the book stream over mobile data (playback/StreamRule): given when no
     * download was asked for or is waiting, it is only kept, and starts none.
     */
    override fun answerMobileData(allow: Boolean) {
        // Stored off the caller's thread (the screens call it on the main thread), in the order given:
        // one coroutine, dispatched to an IO thread, takes the answers one after the other.
        answersGiven.trySend(allow)
    }

    /**
     * [answerMobileData], done: false when the answer could not be stored. It is then not used
     * either, so that downloads and streaming keep to the answer on the phone.
     */
    suspend fun answer(allow: Boolean): Boolean = answering.withLock {
        val s = ready() ?: return@withLock false
        try {
            withContext(Dispatchers.IO) { answers[s.target.recording] = if (allow) MobileDataAnswer.ALLOWED else MobileDataAnswer.DECLINED }
        } catch (e: IOException) {
            return@withLock false
        }
        decided(allow)
        true
    }

    private fun decided(allow: Boolean) {
        val d = _detail.value
        publish { it.copy(mobileAllowed = allow) }
        val asked = d.network == NetworkDecision.ASK_MOBILE_DATA || d.network == NetworkDecision.WAIT_FOR_WIFI || d.queued || d.running
        if (!asked) return
        if (allow && settings?.wifiOnly?.value != true) {
            publish { it.copy(network = null) }
            background?.cancel()
            go(unmeteredOnly = false)
        } else {
            publish { it.copy(network = NetworkDecision.WAIT_FOR_WIFI) }
            if (background != null) {
                background.cancel()
                go(unmeteredOnly = true)
            }
        }
    }

    /** Stops the download; what is downloaded, and the partial file, stay for the next start. */
    override fun pause() {
        background?.cancel()
        inProcess?.cancel()
        publish { it.copy(queued = false, network = null) }
    }

    /** Where part [index]'s finished file is, when the phone has one (checked or not); no disk access. */
    override fun pathOf(index: Int): String? {
        val s = ready() ?: return null
        if (_detail.value.onPhone.getOrNull(index) == null) return null
        return store.file(s.target, index).path
    }

    /** The recording this downloads, once its source has been read; null before and when there is none. */
    val recordingId: String? get() = ready()?.target?.recording

    /**
     * Cancel: stops the download and deletes the part under way; the parts already downloaded and
     * checked stay. The mobile-data answer stays.
     */
    override suspend fun cancel() {
        pause()
        inProcess?.join()
        runLock.withLock {
            val s = currentSource() as? RecordingSource.Ready ?: return
            failures.clear()
            val look = withContext(Dispatchers.IO) {
                store.discardPartials(s.target)
                look()
            }
            publish { it.with(look).copy(failure = null, network = null) }
        }
    }

    /** Deletes the book's audio and everything remembered of it. The mobile-data answer stays. */
    override suspend fun deleteAudio() {
        pause()
        inProcess?.join()
        runLock.withLock {
            val s = currentSource() as? RecordingSource.Ready ?: return
            failures.clear()
            val look = withContext(Dispatchers.IO) {
                store.deleteAll(s.target)
                look()
            }
            publish { it.with(look).copy(failure = null, network = null) }
        }
    }

    /** The verified files on the phone, in listening order, null where a part is not verified: what playback may link. */
    suspend fun verifiedFiles(): List<File?> {
        val s = currentSource() as? RecordingSource.Ready ?: return emptyList()
        return withContext(Dispatchers.IO) {
            store.inventory(s.target).mapIndexed { i, on -> if (on is OnPhone.Present && on.fit.linked) store.file(s.target, i) else null }
        }
    }

    /**
     * Downloads every file that is not verified on the phone, in order. A part that is not the
     * audio, or is missing on the archive, is recorded and the next part is fetched; a network,
     * busy or storage failure ends the run. Called by the background worker, or in [scope].
     */
    suspend fun run(): RunOutcome = runLock.withLock {
        val s = currentSource()
        if (s !is RecordingSource.Ready || s.target.refusal != null) {
            val look = withContext(Dispatchers.IO) { look() }
            publish { it.with(look).copy(queued = false) }
            return RunOutcome.FAILED
        }
        failures.clear()
        publish { it.copy(running = true, queued = false, failure = null, network = null) }
        var stop: DownloadFailure? = null
        var forWifi = false
        try {
            val inventory = withContext(Dispatchers.IO) { store.inventory(s.target) }
            for (remote in s.target.files) {
                val i = remote.index
                val on = inventory.getOrNull(i) ?: continue
                if (on is OnPhone.Present && on.fit.linked) continue
                // On mobile data this recording may not use (confirm 13), no part is fetched.
                if (!mayUse(network(), s.target.recording)) {
                    forWifi = true
                    break
                }
                // A changed part (it still plays, as audio only: P23) stays until its replacement has
                // been verified: the new bytes go to the partial file, which then takes its place in one step.
                setFile(i, FileState.DOWNLOADING, (on as? OnPhone.Partial)?.bytes ?: 0)
                try {
                    val local = fetchWhileAllowed(s.target, i)
                    if (local == null) {
                        forWifi = true
                        break
                    }
                    publish { d -> d.copy(files = d.files.map { if (it.index == i) it.copy(state = FileState.VERIFIED, sizeBytes = local.size, bytesOnPhone = local.size, failure = null) else it }) }
                    // Linked at once, so the part can be read along while the next one downloads.
                    publish { d -> d.copy(onPhone = List(d.files.size) { n -> if (n == i) local else d.onPhone.getOrNull(n) }) }
                } catch (f: DownloadFailure) {
                    failures[i] = f
                    if (f is DownloadFailure.NotTheAudio || f is DownloadFailure.Unavailable) continue
                    stop = f
                    break
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                val failure = stop ?: failures.entries.minByOrNull { it.key }?.value
                val look = look()
                publish { it.with(look).copy(running = false, failure = failure, network = if (forWifi) NetworkDecision.WAIT_FOR_WIFI else it.network) }
            }
        }
        val after = _detail.value
        when {
            after.allVerified -> RunOutcome.DONE
            forWifi -> RunOutcome.WAITING
            stop is DownloadFailure.Network -> RunOutcome.RETRY
            else -> RunOutcome.FAILED
        }
    }

    /**
     * Whether recording [id] may be fetched over [access] (confirm 13): anything but mobile data,
     * or mobile data the person allowed for it. No network at all is not a reason to stop: the
     * transfer fails by itself and is tried again.
     */
    private fun downloadAnswer(id: String) = if (settings?.wifiOnly?.value == true) MobileDataAnswer.DECLINED else answers[id]

    private fun mayUse(access: NetworkAccess?, id: String): Boolean =
        if (settings?.wifiOnly?.value == true) access != null && !access.blocked && access.wifi && !access.metered
        else access == null || access.blocked || !access.metered || answers[id] == MobileDataAnswer.ALLOWED

    /**
     * Part [index]'s transfer, stopped (its partial kept) as soon as the phone moves to mobile data
     * that this recording may not use: null then. The background runner may be held only to "any
     * network" because another queued recording may use mobile data, so the rule is applied here.
     */
    private suspend fun fetchWhileAllowed(t: DownloadTarget, index: Int): LocalFile? = try {
        coroutineScope {
            val fetch = async {
                transfer.fetch(t, index, store, { bytes -> setFile(index, FileState.DOWNLOADING, bytes) }, mayGoOn = { mayUse(network(), t.recording) })
            }
            // Whichever runs the download (the background runner, or this process), the network is watched while it runs.
            val guard = launch {
                networkChanges.collect { access -> if (!mayUse(access, t.recording)) fetch.cancel() }
            }
            try {
                fetch.await()
            } catch (e: CancellationException) {
                if (!fetch.isCancelled || !currentCoroutineContext().isActive) throw e
                null
            } finally {
                guard.cancel()
            }
        }
    } catch (e: NetworkWithheld) {
        // A broken connection is not tried again over a network this recording may not use.
        null
    }

    private suspend fun currentSource(): RecordingSource {
        initialized.await()
        return checkNotNull(known)
    }

    /** A read-along pack may arrive after the shelf started this engine as audio only.
     * A running transfer finishes against its original target. Recheck its bytes on completion. */
    internal suspend fun upgrade(prepared: RecordingSource) {
        require(prepared is RecordingSource.Ready)
        initialized.await()
        _detail.first { !it.checking }
        known = prepared
        scope.launch(Dispatchers.IO) {
            runLock.withLock {
                val inventory = look()
                publish { it.with(inventory) }
            }
        }
    }

    private fun ready(): RecordingSource.Ready? = known as? RecordingSource.Ready

    private fun decideAndGo() {
        val d = _detail.value
        val s = ready()
        if (s == null || d.refusal != null || d.running || d.queued || d.allVerified) return
        val answer = downloadAnswer(s.target.recording)
        when (val decision = NetworkRule.decide(network()?.forDownload(settings?.wifiOnly?.value == true), answer)) {
            NetworkDecision.ASK_MOBILE_DATA -> publish { it.copy(network = decision) }
            else -> {
                publish { it.copy(network = decision.takeUnless { it == NetworkDecision.GO }, failure = null) }
                go(NetworkRule.unmeteredOnly(answer))
            }
        }
    }

    private fun go(unmeteredOnly: Boolean) {
        val bg = background
        if (bg != null) {
            bg.schedule(unmeteredOnly)
            publish { it.copy(queued = true) }
        } else if (inProcess?.isActive != true) {
            inProcess = scope.launch { run() }
        }
    }

    private fun setFile(index: Int, state: FileState, bytes: Long) = publish { d ->
        d.copy(files = d.files.map { if (it.index == index) it.copy(state = state, bytesOnPhone = bytes, failure = null) else it })
    }

    /** What [look] found on the phone, to be merged into the state in one step. */
    private class Look(
        val refusal: DownloadProblem?,
        val files: List<FileDownload>?,
        val fit: PackFit.Verdict?,
        val linked: Set<Int>,
        val onPhone: List<LocalFile?> = emptyList(),
    )

    private fun BookDownload.with(look: Look): BookDownload =
        copy(checking = false, refusal = look.refusal, files = look.files ?: files, fit = look.fit, linked = look.linked, onPhone = look.onPhone)

    /** The files as the phone has them now (on an IO thread), with the last run's failures for files it does not have. */
    private fun look(): Look {
        val s = known ?: return Look(null, null, null, emptySet())
        if (s is RecordingSource.Unavailable) return Look(s.problem, null, null, emptySet())
        s as RecordingSource.Ready
        val t = s.target
        t.refusal?.let { return Look(it, null, null, emptySet()) }
        val inventory = store.inventory(t)
        val files = t.files.mapIndexed { i, f ->
            val failure = failures[i]
            // A size the catalog does not know counts once the file is on the phone.
            val size = f.size ?: (inventory[i] as? OnPhone.Present)?.local?.size ?: 0
            when (val on = inventory[i]) {
                is OnPhone.Present ->
                    if (on.fit.linked) FileDownload(i, f.name, size, on.local.size, FileState.VERIFIED)
                    else FileDownload(i, f.name, size, on.local.size, FileState.CHANGED)
                is OnPhone.Partial -> FileDownload(i, f.name, size, on.bytes, if (failure != null) FileState.FAILED else FileState.PARTLY, failure)
                OnPhone.Absent -> FileDownload(
                    i, f.name, size, 0,
                    when (failure) {
                        null -> FileState.NOT_DOWNLOADED
                        is DownloadFailure.NotTheAudio -> FileState.NOT_THE_AUDIO
                        else -> FileState.FAILED
                    },
                    failure,
                )
            }
        }
        val onPhone = inventory.map { (it as? OnPhone.Present)?.local }
        val fit = t.fit(onPhone) { i -> store.recorded(t, i) }
        return Look(null, files, fit.verdict, fit.linked, onPhone)
    }

    /** One change to [detail], with [state] following it, never reordered by two threads. */
    private fun publish(transform: (BookDownload) -> BookDownload) = synchronized(publishing) {
        val d = transform(_detail.value)
        _detail.value = d
        // What is on the phone first: a reader who sees the state settle finds the files it describes.
        _onPhone.value = d.onPhone
        _parts.value = d.parts
        _state.value = d.toState()
    }
}
