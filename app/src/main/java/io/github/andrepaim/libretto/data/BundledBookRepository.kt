package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Downloading the book's audio files. This build has only [io.github.andrepaim.libretto.fake.SimulatedDownloads];
 * the next step puts the resumable, checksum-checked transfer copied from DistillPod behind it.
 */
interface Downloads {
    val state: StateFlow<DownloadState>
    fun start(book: Book)
}

/** The real book, read from the build's assets once, with its download behind [Downloads]. */
class BundledBookRepository(
    private val files: PackFiles,
    private val downloads: Downloads,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
) : BookRepository {
    private val _book = MutableStateFlow<BookState>(BookState.Loading)
    override val book: StateFlow<BookState> = _book.asStateFlow()
    override val download: StateFlow<DownloadState> get() = downloads.state

    init {
        scope.launch { _book.value = withContext(io) { BundledPack.load(files) } }
    }

    override fun startDownload() {
        val ready = _book.value as? BookState.Ready ?: return
        downloads.start(ready.book)
    }
}
