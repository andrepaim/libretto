package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.recordings.OpenRecording
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import libretto.core.LocalFile
import libretto.core.Position

/**
 * The [BookRepository] of the recording open in the player ([RecordingLibrary.opened]): the screens
 * written for one book (Home's Continue card, the book page, the player, the reader, the
 * companion) keep working, each now about the open recording. The container [attach]es the open
 * recording when it changes; every value here is the open recording's from that moment on, so a
 * reader of `.value` never sees one recording's book with another's download.
 */
class OpenBook(private val scope: CoroutineScope, private val library: RecordingLibrary) : BookRepository {
    private val _book = MutableStateFlow<BookState>(BookState.Loading)
    override val book: StateFlow<BookState> = _book.asStateFlow()
    private val _download = MutableStateFlow<DownloadState>(DownloadState.Checking)
    override val download: StateFlow<DownloadState> = _download.asStateFlow()
    private val _parts = MutableStateFlow<List<PartDownload>>(emptyList())
    override val parts: StateFlow<List<PartDownload>> = _parts.asStateFlow()
    private val _rules = MutableStateFlow<RulesBook?>(null)
    override val rulesBook: StateFlow<RulesBook?> = _rules.asStateFlow()
    private val _installed = MutableStateFlow<InstalledBook?>(null)

    /** The open recording's installed prepared edition; null for an audio-only one, and before one is open. */
    val installed: StateFlow<InstalledBook?> = _installed.asStateFlow()

    private val _onPhone = MutableStateFlow<List<LocalFile?>>(emptyList())

    /** What the open recording has on the phone (its download's `onPhone`). */
    val onPhone: StateFlow<List<LocalFile?>> = _onPhone.asStateFlow()

    private val _streaming = MutableStateFlow<Set<Int>>(emptySet())

    /** The parts (counted from 0) the player takes from their address, not from the phone: "Streaming". */
    override val streaming: StateFlow<Set<Int>> = _streaming.asStateFlow()

    /** The container gives the parts that stream in the recording it gave the player. */
    fun streams(parts: Set<Int>) {
        _streaming.value = parts
    }

    var current: OpenRecording? = null
        private set
    private var mirror: Job? = null

    /** The open recording is now [o] (null: none, and [book] says why). On the caller's thread, at once. */
    fun attach(o: OpenRecording?, book: BookState) {
        mirror?.cancel()
        current = o
        _streaming.value = emptySet()
        _book.value = book
        val installed = (book as? BookState.Ready)?.installed
        _installed.value = installed
        if (o == null) {
            _download.value = DownloadState.NotDownloaded
            _parts.value = emptyList()
            _onPhone.value = emptyList()
            _rules.value = null
            return
        }
        // An audio-only recording has rules too (P3, P5): its places are audio places. A book made up in a test has none.
        val audioOnly = book is BookState.Ready && book.book.readAlong == ReadAlong.AUDIO_ONLY
        fun rules(onPhone: List<LocalFile?>) = installed?.rules(onPhone) ?: if (audioOnly) o.info.rules(onPhone) else null
        val d = o.downloads
        _download.value = d.state.value
        _parts.value = d.parts.value
        _onPhone.value = d.onPhone.value
        _rules.value = rules(d.onPhone.value)
        mirror = scope.launch {
            launch { d.state.collect { _download.value = it } }
            launch { d.parts.collect { _parts.value = it } }
            launch {
                d.onPhone.collect {
                    _onPhone.value = it
                    _rules.value = rules(it)
                }
            }
        }
    }

    /** The open recording [id]'s book is now [book]: the same book under its one name (RecordingLibrary.retitle). */
    fun retitled(id: String, book: BookState) {
        if (current?.id != id || _book.value !is BookState.Ready || book !is BookState.Ready) return
        _book.value = book
        _installed.value = book.installed
    }

    private val id: String? get() = current?.id

    override fun startDownload() { id?.let(library::startDownload) }
    override fun pauseDownload() { id?.let(library::pauseDownload) }
    override fun cancelDownload() { id?.let(library::cancelDownload) }
    override fun answerMobileData(allow: Boolean) { id?.let { library.answerMobileData(it, allow) } }
    override fun deleteAudio() { id?.let(library::deleteAudio) }
}

/**
 * The [PositionStore] of the recording open in the player: the stored place of that recording
 * (its own file, `places/<id>.json`), switched by the container with the open recording. A save
 * goes to the recording open when it is made; [position] has it at once.
 */
class OpenPlace(private val scope: CoroutineScope) : PositionStore {
    private val _position = MutableStateFlow<Position?>(null)
    override val position: StateFlow<Position?> = _position.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val _trouble = MutableStateFlow<PlaceTrouble?>(null)
    override val trouble: StateFlow<PlaceTrouble?> = _trouble.asStateFlow()

    var store: PositionStore? = null
        private set
    private var mirror: Job? = null

    /** The place is now [store]'s (null: no recording open). */
    fun attach(store: PositionStore?) {
        mirror?.cancel()
        this.store = store
        if (store == null) {
            _position.value = null
            _loaded.value = true
            _trouble.value = null
            return
        }
        _position.value = store.position.value
        _loaded.value = store.loaded.value
        _trouble.value = store.trouble.value
        mirror = scope.launch {
            launch { store.position.collect { _position.value = it } }
            launch { store.loaded.collect { _loaded.value = it } }
            launch { store.trouble.collect { _trouble.value = it } }
        }
    }

    /** [p] is about to be saved to [target]: shown at once if [target] is still the open recording's. */
    fun show(p: Position, target: PositionStore) {
        if (store === target) _position.value = p
    }

    override suspend fun save(position: Position) {
        val s = store ?: return
        _position.value = position
        s.save(position)
    }

    override fun dismissTrouble() {
        store?.dismissTrouble()
        _trouble.value = null
    }
}
