package io.github.andrepaim.libretto.ui.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.resume
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The one filled button of the book page. */
enum class PrimaryAction { DOWNLOAD, PLAY, RESUME }

sealed interface BookUiState {
    data object Loading : BookUiState
    data object NoBook : BookUiState

    data class Ready(
        val book: BookCard,
        val readers: List<String>,
        val readBy: String?,
        val durationMs: Long,
        val partCount: Int,
        val sizeBytes: Long,
        val readAlong: ReadAlong,
        val download: DownloadState,
        val resume: Resume?,
        val primary: PrimaryAction,
    ) : BookUiState
}

class BookViewModel(private val books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    val state: StateFlow<BookUiState> = snapshots(books, player, positions).map { s ->
        when (val b = s.book) {
            BookState.Loading -> BookUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> BookUiState.NoBook
            is BookState.Ready -> {
                val resume = resume(s.position, s.rulesBook ?: b.book.withoutTimings())
                BookUiState.Ready(
                    book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong == ReadAlong.READY),
                    readers = b.book.readers,
                    readBy = Format.readBy(b.book.readers),
                    durationMs = b.book.durationMs,
                    partCount = b.book.files.size,
                    sizeBytes = b.book.sizeBytes,
                    readAlong = b.book.readAlong,
                    download = s.download,
                    resume = resume,
                    primary = when (s.download) {
                        DownloadState.NotDownloaded, is DownloadState.Failed -> PrimaryAction.DOWNLOAD
                        // Resume plays from the audio place; with none, Play (P3).
                        is DownloadState.Downloading, DownloadState.Downloaded -> if (resume?.listening != null) PrimaryAction.RESUME else PrimaryAction.PLAY
                    },
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BookUiState.Loading)

    /** Download starts the download; Play and Resume play, and the screen opens the player. */
    fun primary() {
        val ready = state.value as? BookUiState.Ready ?: return
        when (ready.primary) {
            PrimaryAction.DOWNLOAD -> books.startDownload()
            PrimaryAction.PLAY, PrimaryAction.RESUME -> player.play()
        }
    }
}
