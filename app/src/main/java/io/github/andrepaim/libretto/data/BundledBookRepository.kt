package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The real book, read from the build's assets once, off the main thread, with its download behind [Downloads]. */
class BundledBookRepository(
    private val files: PackFiles,
    private val downloads: Downloads,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
) : BookRepository {
    private val _book = MutableStateFlow<BookState>(BookState.Loading)
    override val book: StateFlow<BookState> = _book.asStateFlow()
    override val download: StateFlow<DownloadState> get() = downloads.state

    /** The installed book, once the pack has been read and accepted; null before and when there is none. */
    val installed: StateFlow<InstalledBook?> = book.map { (it as? BookState.Ready)?.installed }.stateIn(scope, SharingStarted.Eagerly, null)

    override val rulesBook: StateFlow<RulesBook?> =
        combine(installed, downloads.onPhone) { book, onPhone -> book?.rules(onPhone) }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch { _book.value = withContext(io) { BundledPack.load(files) } }
    }

    override fun startDownload() {
        val ready = _book.value as? BookState.Ready ?: return
        downloads.start(ready.book.files)
    }
}
