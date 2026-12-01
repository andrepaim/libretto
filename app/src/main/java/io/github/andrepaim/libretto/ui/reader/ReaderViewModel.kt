package io.github.andrepaim.libretto.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

sealed interface ReaderUiState {
    data object Loading : ReaderUiState
    data object NoBook : ReaderUiState

    /**
     * The reader's frame: its top bar and dock. The text itself comes with the next step, from the
     * pack through `core`; until then the column holds the first chapter's heading only.
     */
    data class Ready(
        val bookTitle: String,
        /** The chapter at the reading line: for now the first innermost chapter of the text. */
        val chapterTitle: String?,
        /** The top-level chapter that holds it, when it is a chapter inside a story or part. */
        val partOf: String?,
        val partNumber: Int,
        val partCount: Int,
        val positionMs: Long,
        val partDurationMs: Long,
        val isPlaying: Boolean,
    ) : ReaderUiState
}

class ReaderViewModel(books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    val state: StateFlow<ReaderUiState> = snapshots(books, player, positions).map { s ->
        when (val b = s.book) {
            BookState.Loading -> ReaderUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> ReaderUiState.NoBook
            is BookState.Ready -> {
                val chapters = b.book.chapters
                val top = chapters.firstOrNull { it.level == 1 }
                val inner = chapters.firstOrNull { it.level > 1 }
                val index = s.player.fileIndex.coerceIn(0, b.book.files.lastIndex)
                ReaderUiState.Ready(
                    bookTitle = b.book.title,
                    chapterTitle = (inner ?: top)?.title,
                    partOf = if (inner != null) top?.title else null,
                    partNumber = index + 1,
                    partCount = b.book.files.size,
                    positionMs = s.player.positionMs,
                    partDurationMs = b.book.files[index].durationMs,
                    isPlaying = s.player.isPlaying,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderUiState.Loading)

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
    fun back15() = player.seekBy(-15_000)
    fun forward30() = player.seekBy(30_000)

    fun previousPart() {
        val p = player.state.value
        if (p.fileIndex > 0) player.skipToFile(p.fileIndex - 1)
    }

    fun nextPart() {
        val p = player.state.value
        if (p.fileIndex < p.fileDurationsMs.lastIndex) player.skipToFile(p.fileIndex + 1)
    }
}
