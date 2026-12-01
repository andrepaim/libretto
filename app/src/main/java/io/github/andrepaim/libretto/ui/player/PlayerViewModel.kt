package io.github.andrepaim.libretto.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

sealed interface PlayerUiState {
    data object Loading : PlayerUiState
    data object NoBook : PlayerUiState

    data class Ready(
        val book: BookCard,
        val readBy: String?,
        val readAlong: ReadAlong,
        /** LibriVox's section title of the current file, or "Part n". */
        val partTitle: String,
        val partNumber: Int,
        val partCount: Int,
        val positionMs: Long,
        val partDurationMs: Long,
        val bookPositionMs: Long,
        val bookDurationMs: Long,
        val isPlaying: Boolean,
        val speed: Float,
        val download: DownloadState,
    ) : PlayerUiState
}

class PlayerViewModel(books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    val state: StateFlow<PlayerUiState> = snapshots(books, player, positions).map { s ->
        when (val b = s.book) {
            BookState.Loading -> PlayerUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> PlayerUiState.NoBook
            is BookState.Ready -> {
                val p = s.player
                val index = p.fileIndex.coerceIn(0, b.book.files.lastIndex)
                PlayerUiState.Ready(
                    book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong == ReadAlong.READY),
                    readBy = Format.readBy(b.book.readers),
                    readAlong = b.book.readAlong,
                    partTitle = b.book.files[index].title ?: "Part ${index + 1}",
                    partNumber = index + 1,
                    partCount = b.book.files.size,
                    positionMs = p.positionMs,
                    partDurationMs = b.book.files[index].durationMs,
                    bookPositionMs = b.book.files.take(index).sumOf { it.durationMs } + p.positionMs,
                    bookDurationMs = b.book.durationMs,
                    isPlaying = p.isPlaying,
                    speed = p.speed,
                    download = s.download,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlayerUiState.Loading)

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
    fun back15() = player.seekBy(-15_000)
    fun forward30() = player.seekBy(30_000)

    /** The scrubber, released at [fraction] of the current part. */
    fun seekToFraction(fraction: Float) {
        val p = player.state.value
        player.seekTo(p.fileIndex, (p.fileDurationMs * fraction.coerceIn(0f, 1f)).toLong())
    }
}
