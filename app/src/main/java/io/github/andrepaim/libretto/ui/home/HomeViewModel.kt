package io.github.andrepaim.libretto.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.miniPlayer
import io.github.andrepaim.libretto.ui.resume
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The one book as a cover: what Home's shelf and the covers on other screens show. */
data class BookCard(val librivoxId: Long, val title: String, val author: String?, val readAlongReady: Boolean)

sealed interface HomeUiState {
    data object Loading : HomeUiState
    data object NoBook : HomeUiState
    data class Unreadable(val reason: String) : HomeUiState

    data class Ready(
        val book: BookCard,
        val readBy: String?,
        /** The Continue card, or none when there is no place yet (position-rules.md P3). */
        val resume: Resume?,
        val mini: MiniPlayer?,
    ) : HomeUiState
}

class HomeViewModel(books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    val state: StateFlow<HomeUiState> = snapshots(books, player, positions).map { s ->
        when (val b = s.book) {
            BookState.Loading -> HomeUiState.Loading
            BookState.NoBook -> HomeUiState.NoBook
            is BookState.Unreadable -> HomeUiState.Unreadable(b.reason)
            is BookState.Ready -> HomeUiState.Ready(
                book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong == ReadAlong.READY),
                readBy = Format.readBy(b.book.readers),
                resume = s.position?.resume(),
                mini = miniPlayer(s.player, s.position),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeUiState.Loading)

    /** The Continue card's Resume: plays from the place; the screen then opens the player. */
    fun resume() = player.play()

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
}
