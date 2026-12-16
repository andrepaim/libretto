package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.download.RecordingSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.Position
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Source for the bundled edition. The library also looks for downloads by recording. [load] gives
 * the installed book for a prepared recording it has (or why it cannot be installed), and null
 * for any other recording, which then plays as audio only.
 */
fun interface PackSource {
    suspend fun load(recording: String): BookState?

    companion object {
        /** The build's one prepared edition, read once through [source]. */
        fun bundled(source: suspend () -> BookState) = PackSource { id ->
            when (val s = source()) {
                is BookState.Ready -> s.takeIf { it.book.librivoxId == id }
                else -> null
            }
        }
    }
}

/**
 * How the place of a recording being opened is set, from the place of the recording open before
 * ([from], null when none was) and its own stored place ([stored]), with [to] the recording as the
 * position rules see it: switching to another recording of the same work (position-rules.md
 * P31 to P35), or the start of a part the person chose (P32). The result's position is stored under
 * it, and its notice (P21, P23, P17 at the switch) is given to [RecordingLibrary.onArrived].
 */
fun interface Arrival {
    fun place(from: Position?, stored: Position?, to: RulesBook, now: Long): libretto.core.Outcome
}

/**
 * The [Recordings] of the app: the shelf in [shelfStore], each recording's place in [places], each
 * recording's download made by [downloadsFor] (in the app an `AudioDownloads` behind the
 * `DownloadQueue`), prepared editions from [packs].
 *
 * At start it reads the shelf, puts the build's own recording on it ([bundled]; its description is
 * brought up to date if the build changed it), and opens the recording opened last (or else the
 * one played last, or the build's). Everything runs in [scope] (the process's main-thread scope in
 * the app); the stores do their own reading and writing off it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingLibrary(
    private val scope: CoroutineScope,
    private val shelfStore: ShelfStore,
    private val places: PositionStores,
    private val packs: PackSource,
    private val bundled: suspend () -> BookState,
    private val downloadsFor: (id: String, source: suspend () -> RecordingSource) -> Downloads,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The listing kept by the app for a process with no catalog open (the download worker's); none in the tests by default. */
    private val storedListing: ListingStore? = null,
    /** How long a download about to run waits for the catalog's word while the container is [judging]. */
    private val judgeWaitMs: Long = JUDGE_WAIT_MS,
    private val downloaded: suspend (RecordingInfo) -> BookState.Ready? = { null },
) : Recordings {
    private val engines = ConcurrentHashMap<String, Downloads>()
    private val switching = Mutex()

    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _opened = MutableStateFlow<OpenRecording?>(null)

    /** The open recording, once its edition (if any) is read; null before [loaded] and when none is open. */
    val opened: StateFlow<OpenRecording?> = _opened.asStateFlow()

    private val _openBook = MutableStateFlow<BookState>(BookState.Loading)

    /** What the screens show of the open recording: Loading, then its book, or NoBook (or the build's problem) when none. */
    val openBook: StateFlow<BookState> = _openBook.asStateFlow()

    override val open: StateFlow<String?> = opened.map { it?.id }.stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Called with the recording open now just before another is opened, so that the container
     * saves its place from the player first. Set by the container.
     */
    var beforeSwitch: (String?) -> Unit = {}

    /** Called just before [id]'s audio is deleted, when it is open, so that nothing plays a file that is going. */
    var stopPlayback: (String) -> Unit = {}

    /**
     * The recordings on the shelf the catalog in use no longer lists (docs/formats.md section 15,
     * "Recordings that disappear"), set by the container as the catalog changes. They stay on the
     * shelf with their places and what is downloaded, and play that; their parts' addresses are
     * withheld, so nothing of them streams or downloads, until a catalog lists them again. A
     * recording the catalog has not yet been asked about (the first moments of a launch, one just
     * added) does not stream either ([Listing.withholds]).
     */
    val listing = MutableStateFlow(Listing())

    /**
     * Set by the container, which works out [listing] from the catalog ([judge]). A download about
     * to run ([downloadsOf]) then waits for the catalog to have said whether its recording is still
     * listed (at most [judgeWaitMs]). A process the download worker started on its own has no
     * catalog and no container: it goes by the listing the app kept ([storedListing]), and fetches
     * nothing of a recording that listing does not judge.
     */
    @Volatile var judging: Boolean = false

    /**
     * What the catalog in use says of the shelf's recordings, from the container. [keep]: it is
     * the catalog of every recording, settled, so the listing is also kept for a process with no
     * catalog open (the download worker's, docs/formats.md section 19).
     */
    fun judge(l: Listing, keep: Boolean) {
        listing.value = l
        val store = storedListing ?: return
        if (keep) scope.launch(kotlinx.coroutines.Dispatchers.IO) { store.write(l) }
    }

    init {
        // A recording that leaves the catalog stops downloading at once; its queued download is dropped.
        scope.launch {
            listing.collect { l ->
                for (id in l.unlisted) {
                    val d = engines[id] ?: continue
                    if (d.state.value.let { it is DownloadState.Downloading || it is DownloadState.Waiting }) d.pause()
                }
            }
        }
        scope.launch {
            val build = bundled()
            shelfStore.loaded.first { it }
            seed(build)
            val shelf = shelfStore.shelf.value
            val first = shelf.open?.takeIf { shelf[it] != null }
                ?: shelf.entries.filter { it.lastPlayedAt != null }.maxByOrNull { it.lastPlayedAt!! }?.id
                ?: (build as? BookState.Ready)?.book?.librivoxId?.takeIf { shelf[it] != null }
                ?: shelf.entries.firstOrNull()?.id
            val o = first?.let { resolve(it) }
            // The book first: whoever follows the open recording finds its book already there.
            _openBook.value = o?.book ?: (build as? BookState.Unreadable) ?: BookState.NoBook
            _opened.value = o
            _loaded.value = true
        }
    }

    /** The build's own prepared recording, as the shelf describes it; null when the build has none. */
    suspend fun bundledInfo(): RecordingInfo? {
        val ready = bundled() as? BookState.Ready ?: return null
        return ready.installed?.let(RecordingInfo::of) ?: fromBook(ready.book)
    }

    /** The build's recording on the shelf, added the first time and its description kept up to date. */
    private suspend fun seed(build: BookState) {
        val ready = build as? BookState.Ready ?: return
        val info = ready.installed?.let(RecordingInfo::of) ?: fromBook(ready.book)
        val now = clock()
        shelfStore.update { s ->
            val had = s[info.id]
            // The name stays the one kept on the shelf: the catalog's, once it has said (retitle).
            val kept = had?.let { info.copy(title = it.recording.title.ifBlank { info.title }) }
            val next = if (had == null) s.with(StoredRecording(info, addedAt = now)) else if (had.recording != kept) s.with(had.copy(recording = kept!!)) else s
            if (next.open == null) next.copy(open = info.id) else next
        }
    }

    /**
     * Recording [id] is called [title] from now on: the catalog's title for it (LibriVox's, with the
     * article it drops restored), so that one recording has one name on every screen. Kept on the
     * shelf; the open recording's book is renamed at once, without reloading the player.
     */
    fun retitle(id: String, title: String) {
        if (title.isBlank()) return
        scope.launch {
            shelfStore.loaded.first { it }
            val had = shelfStore.shelf.value[id] ?: return@launch
            if (had.recording.title == title) return@launch
            shelfStore.update { s -> s[id]?.let { s.with(it.copy(recording = it.recording.copy(title = title))) } ?: s }
            val o = _opened.value
            if (o?.id == id) {
                val book = o.book.titled(title)
                _openBook.value = book
                onRetitled(id, book)
            }
        }
    }

    /** Told when the open recording's book is renamed ([retitle]); the container renames what the screens show. */
    var onRetitled: (String, BookState) -> Unit = { _, _ -> }

    /** A book made up in a test has no pack behind it: it is the build's prepared recording all the same. */
    private fun fromBook(b: BookInfo) = RecordingInfo(
        b.librivoxId, b.title, listOfNotNull(b.author), b.readers,
        b.files.map { PartInfo(it.name, it.title, it.url ?: "", it.durationMs, it.sizeBytes, it.sha1.ifEmpty { null }) },
        prepared = true,
    )

    private suspend fun bookOf(entry: StoredRecording): BookState {
        // The shelf can predate the pack, including after an interrupted install.
        val prepared = (if (entry.recording.prepared) packs.load(entry.id) else null) ?: downloaded(entry.recording)
        return when (prepared) {
            // Under the name kept on the shelf, as everywhere else.
            is BookState.Ready -> prepared.titled(entry.recording.title)
            is BookState.Unreadable -> prepared
            // Audio only; also a recording whose prepared edition is no longer on the phone.
            else -> BookState.Ready(entry.recording.copy(prepared = false).bookInfo(), null)
        }
    }

    /** Keep the audio, position, shelf and worker. Reattach the reader even for the current book. */
    suspend fun activate(ready: BookState.Ready) {
        val installed = requireNotNull(ready.installed)
        val id = installed.recording
        loaded.first { it }
        switching.withLock {
            val entry = shelfStore.shelf.value[id] ?: return
            val info = RecordingInfo.of(installed).copy(title = entry.recording.title, language = entry.recording.language)
            shelfStore.update { s -> s[id]?.let { s.with(it.copy(recording = info)) } ?: s }
            val engine = engines[id]
            if (engine is AudioDownloads) engine.upgrade(RecordingSource.of(installed))
            val open = _opened.value?.takeIf { it.id == id } ?: return
            beforeSwitch(id)
            val book = ready.titled(info.title)
            _openBook.value = book
            _opened.value = OpenRecording(id, info, book, open.downloads, open.positions)
        }
    }

    override suspend fun preview(id: String): RecordingPreview? {
        loaded.first { it }
        val current = opened.value?.takeIf { it.id == id }
        val entry = shelfStore.shelf.value[id]
        val book = (current?.book ?: entry?.let { bookOf(it) } ?: packs.load(id)) as? BookState.Ready ?: return null
        if (book.book.librivoxId != id) return null
        val local = if (entry != null) engine(id).onPhone.value else emptyList()
        return RecordingPreview(book, book.installed?.linked(local).orEmpty())
    }

    private suspend fun resolve(id: String): OpenRecording? {
        val entry = shelfStore.shelf.value[id] ?: return null
        return OpenRecording(id, entry.recording, bookOf(entry), engine(id), places.of(id))
    }

    /** [id]'s download, made on first use; its source is read when it starts, from the shelf as it is then. */
    private fun engine(id: String): Downloads = engines.getOrPut(id) {
        downloadsFor(id) {
            val entry = shelfStore.shelf.value[id]
            if (entry == null) {
                RecordingSource.Unavailable(io.github.andrepaim.libretto.data.DownloadProblem.NoBook)
            } else {
                val installed = (bookOf(entry) as? BookState.Ready)?.installed
                // With its addresses even when the catalog no longer lists it: they also say where its
                // files are on the phone, and what is downloaded still plays. Nothing is fetched for
                // it: [startDownload] and [downloadsOf] refuse it, and [listing] stops a running download.
                when {
                    installed != null && installed.list != null -> RecordingSource.of(installed)
                    else -> RecordingSource.of(entry.recording.copy(prepared = installed != null), installed?.pack)
                }
            }
        }
    }

    /**
     * The download of recording [id], for the background runner (also of a fresh process); null
     * when it is not on the shelf, or the catalog no longer lists it (docs/formats.md section 15):
     * the queue then drops it. While the container is [judging], it waits for the catalog's word
     * first; without it (a fresh process of the worker's, or no word in time) it goes by the listing
     * the app kept for this build. When neither says, nothing of it may be fetched yet:
     * [io.github.andrepaim.libretto.download.NotYet] is thrown, and the queue keeps it for later.
     */
    suspend fun downloadsOf(id: String): Downloads? {
        shelfStore.loaded.first { it }
        if (shelfStore.shelf.value[id] == null) return null
        // The build's own recording is described by the build, not the catalog: never withheld.
        if (bundledInfo()?.id == id) return engine(id)
        if (judging) withTimeoutOrNull(judgeWaitMs) { listing.first { id in it.judged } }
        val known = listing.value.takeIf { id in it.judged }
            ?: storedListing?.let { s -> withContext(kotlinx.coroutines.Dispatchers.IO) { s.read() } }?.takeIf { id in it.judged }
            ?: throw io.github.andrepaim.libretto.download.NotYet("whether the catalog lists recording $id is not known yet")
        return if (id in known.unlisted) null else engine(id)
    }

    /**
     * The downloads of shelf recording [id] whatever the catalog says of it, to look at what is on
     * the phone (the transcripts of a recording no longer listed, issue #88); null when it is not on
     * the shelf. Nothing is fetched through it for an unlisted recording: [startDownload] and
     * [listing] refuse that, as for [downloadsOf].
     */
    suspend fun downloadsOnPhone(id: String): Downloads? {
        shelfStore.loaded.first { it }
        if (shelfStore.shelf.value[id] == null) return null
        return engine(id)
    }

    // ------------------------------------------------------------------ the shelf

    override val shelf: StateFlow<List<ShelfItem>> = combine(shelfStore.shelf, open, ::Pair).flatMapLatest { (s, openId) ->
        if (s.entries.isEmpty()) flowOf(emptyList())
        else combine(s.entries.map { e -> item(e, openId == e.id) }) { it.toList() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private fun item(e: StoredRecording, isOpen: Boolean) = engine(e.id).let { d ->
        combine(d.state, d.parts, places.of(e.id).position) { state, parts, place ->
            ShelfItem(
                e.recording, e.addedAt, e.lastPlayedAt, e.finished, state, parts.sumOf { it.bytesOnPhone },
                Progress.of(e.recording, place?.audio, e.finished), isOpen, place,
            )
        }
    }

    override val storage: StateFlow<AudioStorage> = shelf.map { items -> AudioStorage(items.sumOf { it.bytesOnPhone }, items.associate { it.recording.id to it.bytesOnPhone }) }
        .stateIn(scope, SharingStarted.Eagerly, AudioStorage())

    override fun add(recording: RecordingInfo) {
        scope.launch {
            shelfStore.loaded.first { it }
            val now = clock()
            shelfStore.update { s ->
                val had = s[recording.id]
                s.with(had?.copy(recording = recording) ?: StoredRecording(recording, addedAt = now))
            }
        }
    }

    override fun open(id: String) = open(id, null)

    /**
     * Opens [id] as [open] does; with [arrival], its place is first set from the place of the
     * recording open now and stored under [id] (switching recordings, or a part chosen to start at).
     */
    fun open(id: String, arrival: Arrival?) {
        val from = _opened.value?.id
        if (from == id) return
        // The place of the recording open now is taken from the player at once, before anything changes.
        beforeSwitch(from)
        scope.launch {
            switching.withLock {
                _loaded.first { it }
                val o = resolve(id) ?: return@withLock
                if (arrival != null) arrive(o, from, arrival)
                shelfStore.update { it.copy(open = id) }
                _openBook.value = o.book
                _opened.value = o
            }
        }
    }

    private suspend fun arrive(o: OpenRecording, from: String?, arrival: Arrival) {
        val source = from?.let { places.of(it) }?.also { s -> s.loaded.first { it } }?.position?.value
        o.positions.loaded.first { it }
        val rules = rulesOf(o) ?: return
        val out = arrival.place(source, o.positions.position.value, rules, clock())
        o.positions.save(out.position)
        out.notice?.let { onArrived(o.id, it) }
    }

    /** Told the notice the rules gave when a recording was opened with an [Arrival]; the container shows it on the player. */
    var onArrived: (String, libretto.core.Notice) -> Unit = { _, _ -> }

    /** [o] as the position rules see it now: its timing map when prepared, its parts on the phone. */
    private suspend fun rulesOf(o: OpenRecording): RulesBook? {
        o.downloads.state.first { it != DownloadState.Checking }
        val onPhone = o.downloads.onPhone.value
        val ready = o.book as? BookState.Ready ?: return null
        return ready.installed?.rules(onPhone)
            ?: if (ready.book.readAlong == ReadAlong.AUDIO_ONLY) o.info.rules(onPhone) else ready.book.withoutTimings()
    }

    override fun remove(id: String) {
        scope.launch {
            switching.withLock {
                if (_opened.value?.id == id) {
                    beforeSwitch(id)
                    stopPlayback(id)
                    _openBook.value = BookState.NoBook
                    _opened.value = null
                }
                engine(id).deleteAudio()
                shelfStore.update { s -> s.copy(entries = s.entries.filterNot { it.id == id }, open = s.open.takeUnless { it == id }) }
            }
        }
    }

    override fun setFinished(id: String, finished: Boolean) = change(id) { e ->
        if (finished == e.finished) e else e.copy(finishedAt = if (finished) clock() else null)
    }

    /** [id] was listened to [at] (the time listening set its place): the shelf's "last played", which only moves forward. */
    fun played(id: String, at: Long) {
        val had = shelfStore.shelf.value[id] ?: return
        if ((had.lastPlayedAt ?: Long.MIN_VALUE) >= at) return
        change(id) { e -> if ((e.lastPlayedAt ?: Long.MIN_VALUE) < at) e.copy(lastPlayedAt = at) else e }
    }

    private fun change(id: String, f: (StoredRecording) -> StoredRecording) {
        scope.launch { shelfStore.update { s -> s[id]?.let { s.with(f(it)) } ?: s } }
    }

    // ------------------------------------------------------------------ downloads

    private fun onShelf(id: String) = shelfStore.shelf.value[id] != null

    /** Nothing is fetched for a recording the catalog no longer lists (docs/formats.md section 15). */
    override fun startDownload(id: String) {
        if (onShelf(id) && id !in listing.value.unlisted) engine(id).start(emptyList())
    }

    override fun pauseDownload(id: String) {
        if (onShelf(id)) engine(id).pause()
    }

    override fun cancelDownload(id: String) {
        if (onShelf(id)) scope.launch { engine(id).cancel() }
    }

    override fun deleteAudio(id: String) {
        if (!onShelf(id)) return
        if (_opened.value?.id == id) stopPlayback(id)
        scope.launch { engine(id).deleteAudio() }
    }

    override fun answerMobileData(id: String, allow: Boolean) {
        if (onShelf(id)) engine(id).answerMobileData(allow)
    }

    override fun download(id: String): StateFlow<DownloadState> = if (onShelf(id)) engine(id).state else NOT_DOWNLOADED

    override fun parts(id: String): StateFlow<List<PartDownload>> = if (onShelf(id)) engine(id).parts else NO_PARTS

    companion object {
        /** How long a download about to run waits for the catalog to say whether its recording is listed. */
        const val JUDGE_WAIT_MS = 30_000L

        private val NOT_DOWNLOADED: StateFlow<DownloadState> = MutableStateFlow<DownloadState>(DownloadState.NotDownloaded).asStateFlow()
        private val NO_PARTS: StateFlow<List<PartDownload>> = MutableStateFlow<List<PartDownload>>(emptyList()).asStateFlow()
    }
}

/**
 * What the catalog in use has said of the shelf's recordings: [judged] are the ones it was asked
 * about (the build's own recording among them, never unlisted), and [unlisted] those of
 * them it no longer lists.
 */
data class Listing(val judged: Set<String> = emptySet(), val unlisted: Set<String> = emptySet()) {
    /** Whether [id]'s parts may not stream: it is no longer listed, or the catalog has not said yet. */
    fun withholds(id: String): Boolean = id !in judged || id in unlisted
}
