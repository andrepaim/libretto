package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The real book, from [source] (read once per process, off the main thread), with its download
 * behind [Downloads]. [stopPlayback] is called before the audio is deleted, so nothing plays a
 * file that is going.
 */
class BundledBookRepository(
    private val source: BookSource,
    private val downloads: Downloads,
    private val scope: CoroutineScope,
    private val stopPlayback: () -> Unit = {},
) : BookRepository {
    private val _book = MutableStateFlow<BookState>(BookState.Loading)
    override val book: StateFlow<BookState> = _book.asStateFlow()
    override val download: StateFlow<DownloadState> get() = downloads.state
    override val parts: StateFlow<List<PartDownload>> get() = downloads.parts

    /** The installed book, once the pack has been read and accepted; null before and when there is none. */
    val installed: StateFlow<InstalledBook?> = book.map { (it as? BookState.Ready)?.installed }.stateIn(scope, SharingStarted.Eagerly, null)

    override val rulesBook: StateFlow<RulesBook?> =
        combine(installed, downloads.onPhone) { book, onPhone -> book?.rules(onPhone) }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch { _book.value = source.load() }
    }

    override fun startDownload() {
        val ready = _book.value as? BookState.Ready ?: return
        downloads.start(ready.book.files)
    }

    override fun pauseDownload() = downloads.pause()

    override fun answerMobileData(allow: Boolean) = downloads.answerMobileData(allow)

    override fun deleteAudio() {
        stopPlayback()
        scope.launch { downloads.deleteAudio() }
    }

    override fun cancelDownload() {
        scope.launch { downloads.cancel() }
    }
}
