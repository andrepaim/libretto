package io.github.andrepaim.libretto.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What runs the queue when the app is not in front: WorkManager in the app ([WorkManagerBackground]),
 * nothing in the JVM tests, where the queue runs in its own scope.
 */
interface QueueRunner {
    /**
     * Arranges for [DownloadQueue.runAll] to be called once the network allows: on any network when
     * [anyNetwork], else unmetered only. [running]: asked from inside a run, which the next follows.
     */
    fun schedule(anyNetwork: Boolean, running: Boolean = false)

    /** At start, with recordings queued: makes sure a run is arranged, keeping one that is (it may be this very run). */
    fun ensure(anyNetwork: Boolean) = schedule(anyNetwork)

    /** Nothing is queued any more: the arranged run is not needed. */
    fun cancel()

    /** Whether a run is arranged or under way, as the runner knows it, also across a restart. */
    val pending: Flow<Boolean> get() = emptyFlow()
}

/**
 * The engine lookup's answer for a queued recording that may not be fetched yet (whether the
 * catalog still lists it is not known in this process): it stays queued, and the run is tried again
 * later ([RunOutcome.RETRY]), or when the listing becomes known ([DownloadQueue.kick]).
 */
class NotYet(message: String) : Exception(message)

/**
 * Several recordings' downloads, one recording at a time, in the order they were asked for. Each
 * recording's [AudioDownloads] is given [backgroundFor] its id as its [Background]: starting it
 * puts it in the queue, pausing or cancelling it takes it out (and stops it if it is the one
 * running), and the others go on.
 *
 * The queue is kept in [file] (one line per recording: its id, and whether it keeps to unmetered
 * networks), so that it survives a restart and a worker started in a fresh process finds it. The
 * runner (WorkManager) calls [runAll]; without one the queue runs itself in [scope]. On mobile
 * data, a recording whose download keeps to Wi-Fi waits and the next one allowed goes first.
 */
class DownloadQueue(
    private val file: File?,
    private val scope: CoroutineScope,
    private val network: () -> NetworkAccess?,
    private val runner: QueueRunner?,
    private val engine: suspend (String) -> AudioDownloads?,
) {
    /**
     * A queued recording. [token] tells one request from the next for the same recording (a new
     * network rule queues it again while its old run is still stopping): a run takes out only the
     * item it ran. Not stored.
     */
    data class Item(val id: String, val unmeteredOnly: Boolean, val token: Long = 0)

    private val items = MutableStateFlow<List<Item>>(emptyList())
    private val tokens = java.util.concurrent.atomic.AtomicLong()

    /** The recordings waiting or downloading, in order. */
    val queued: StateFlow<List<String>> = MutableStateFlow<List<String>>(emptyList()).also { out ->
        scope.launch { items.collect { list -> out.value = list.map { it.id } } }
    }.asStateFlow()

    private val _current = MutableStateFlow<String?>(null)

    /** The recording downloading now, or null. */
    val current: StateFlow<String?> = _current.asStateFlow()

    private val loaded = CompletableDeferred<Unit>()
    private val runLock = Mutex()
    private val lock = Any()
    @Volatile private var running: Deferred<RunOutcome>? = null
    @Volatile private var runningId: String? = null

    init {
        scope.launch(Dispatchers.IO) {
            val stored = read()
            synchronized(lock) { items.value = (stored + items.value).distinctBy { it.id } }
            loaded.complete(Unit)
            if (stored.isNotEmpty()) runner?.ensure(anyNetwork = stored.any { !it.unmeteredOnly })
        }
        runner?.let { r ->
            scope.launch {
                var seen = false
                r.pending.collect { pending ->
                    // The runner's work ended with recordings still queued and none running here:
                    // it was stopped from the notification (Pause), or gave up. They are paused.
                    if (pending) seen = true
                    else if (seen && runningId == null && items.value.isNotEmpty()) change { emptyList() }
                }
            }
        }
    }

    /** The [Background] of recording [id]'s download. */
    fun backgroundFor(id: String): Background = object : Background {
        override fun schedule(unmeteredOnly: Boolean) = enqueue(id, unmeteredOnly)
        override fun cancel() = remove(id)
        override val pending: Flow<Boolean> get() = items.map { list -> list.any { it.id == id } }
    }

    private fun enqueue(id: String, unmeteredOnly: Boolean) {
        val item = Item(id, unmeteredOnly, tokens.incrementAndGet())
        val r = runner
        if (r == null) {
            change { list -> if (list.any { it.id == id }) list.map { if (it.id == id) item else it } else list + item }
            // Always a run of its own: one already under way may be past its last look at the queue.
            // Runs take turns (runLock); one that finds nothing to do ends at once.
            scope.launch { runAll(retry = false) }
            return
        }
        // The runner keeps its work across a restart, so it is given the request only once the
        // queue's file holds it: a worker started after the process died finds what it was asked for.
        changeThen(transform = { list -> if (list.any { it.id == id }) list.map { if (it.id == id) item else it } else list + item }) {
            // A run under way takes the new recording in its turn.
            if (runningId == null && items.value.any { it.token == item.token }) r.schedule(anyNetwork = items.value.any { !it.unmeteredOnly })
        }
    }

    private fun remove(id: String) {
        change { list -> list.filterNot { it.id == id } }
        // After the change: a run that registers its job does so only while the item is still queued.
        if (runningId == id) running?.cancel()
        if (items.value.isEmpty() && runningId == null) runner?.cancel()
    }

    /**
     * Downloads the queued recordings, one at a time, each as far as it goes; a recording that
     * finishes, or stops for a reason trying again will not help soon, leaves the queue. Returns
     * [RunOutcome.RETRY] when a connection failed and [retry] allows the runner to try again later
     * (the recording stays first); otherwise that recording leaves the queue too, with its problem
     * shown. Recordings that must wait for Wi-Fi are left queued, and the runner is asked again;
     * so is one that stopped part-way because the phone moved to mobile data it may not use
     * ([RunOutcome.WAITING]), while the others go on.
     */
    suspend fun runAll(retry: Boolean): RunOutcome = runLock.withLock {
        loaded.await()
        // Requests that stopped to wait for Wi-Fi in this run: they stay queued, and are not tried again in it.
        val waiting = HashSet<Long>()
        // Requests whose recording may not be fetched yet (NotYet): they stay queued, for a later run.
        var notYet = false
        while (true) {
            val net = network()
            val next = items.value.firstOrNull { it.token !in waiting && net != null && !net.blocked && (!net.metered || !it.unmeteredOnly) } ?: break
            val eng = try {
                engine(next.id)
            } catch (e: NotYet) {
                waiting += next.token
                notYet = true
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A fault in one recording's lookup takes it out of the queue; the others go on.
                change { list -> list.filterNot { it == next } }
                continue
            }
            if (eng == null) {
                change { list -> list.filterNot { it.id == next.id } }
                continue
            }
            // Paused (or asked again) while its engine was looked up: not this request any more. The
            // check and the job's registration are one step against [remove], which then finds the job.
            val job = synchronized(lock) {
                if (items.value.none { it.token == next.token }) null
                else scope.async(start = CoroutineStart.LAZY) { eng.run() }.also {
                    running = it
                    runningId = next.id
                }
            } ?: continue
            _current.value = next.id
            job.start()
            val outcome = try {
                job.await()
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) {
                    job.cancel()
                    throw e
                }
                null // this recording was paused; the others go on
            } catch (e: Exception) {
                // Anything but a DownloadFailure (which the engine reports itself) must not end the
                // run: the worker would fail, and the queue be emptied for every recording. This
                // one leaves the queue, as a recording that failed does.
                RunOutcome.FAILED
            } finally {
                running = null
                runningId = null
                _current.value = null
            }
            if (outcome == RunOutcome.RETRY && retry) return RunOutcome.RETRY
            if (outcome == RunOutcome.WAITING) {
                // The phone moved to mobile data this recording may not use: it waits for Wi-Fi.
                waiting += next.token
                change { list -> list.map { if (it == next) it.copy(unmeteredOnly = true) else it } }
                continue
            }
            // Only the request this run took: one queued again meanwhile (a new network rule) stays.
            change { list -> list.filterNot { it == next } }
        }
        val left = items.value
        // Waiting for the catalog's word: the runner tries again after a while (not at once, which
        // would only find the same), or sooner when the app has the word ([kick]).
        if (notYet && left.isNotEmpty()) return RunOutcome.RETRY
        if (left.isNotEmpty()) runner?.schedule(anyNetwork = left.any { !it.unmeteredOnly }, running = true)
        RunOutcome.DONE
    }

    /**
     * The catalog's word on the shelf's recordings has come (the app judged them): recordings left
     * queued for it run now rather than after the runner's wait. Nothing changes while a run is under way here.
     */
    fun kick() {
        val left = items.value
        if (left.isEmpty() || runningId != null) return
        val r = runner
        if (r != null) r.schedule(anyNetwork = left.any { !it.unmeteredOnly })
        else scope.launch { runAll(retry = false) }
    }

    private fun change(transform: (List<Item>) -> List<Item>) = changeThen(transform) {}

    /**
     * [transform]s the queue in memory at once, writes the queue's file off the caller's thread,
     * then calls [then] there. The file is written with the queue as it is when it is written (a
     * later change writes it again), so after [then] is called it holds this change or a newer one.
     */
    private fun changeThen(transform: (List<Item>) -> List<Item>, then: () -> Unit) {
        synchronized(lock) { items.value = transform(items.value) }
        // Without a file (the tests), there is nothing to wait for.
        val f = file ?: return then()
        scope.launch(Dispatchers.IO) {
            loaded.await()
            synchronized(lock) { write(f, items.value) }
            then()
        }
    }

    private fun read(): List<Item> {
        val f = file ?: return emptyList()
        if (!f.isFile) return emptyList()
        return runCatching {
            f.readLines().mapNotNull { line ->
                val p = line.split('\t')
                if (p.size == 2 && p[0].isNotBlank()) Item(p[0], p[1] != "any", tokens.incrementAndGet()) else null
            }
        }.getOrDefault(emptyList())
    }

    private fun write(f: File, list: List<Item>) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(list.joinToString("") { "${it.id}\t${if (it.unmeteredOnly) "unmetered" else "any"}\n" })
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // Kept in memory; the next change writes it again.
        }
    }

    /** For the worker's notification: the queued recordings' engines, read off the main thread. */
    suspend fun engineOf(id: String): AudioDownloads? = withContext(Dispatchers.IO) { engine(id) }
}
