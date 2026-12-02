package io.github.andrepaim.libretto.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.PlaceTrouble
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The one book as a cover: what Home's shelf and the covers on other screens show. */
data class BookCard(val librivoxId: String, val title: String, val author: String?, val readAlongReady: Boolean)

sealed interface HomeUiState {
    data object Loading : HomeUiState
    data object NoBook : HomeUiState
    data class Unreadable(val reason: String) : HomeUiState

    data class Ready(
        val book: BookCard,
        val readBy: String?,
        /** The Continue card (position-rules.md P1 to P3), or none when there is no place yet (P3). */
        val resume: Resume?,
        val mini: MiniPlayer?,
        /** A stored place that could not be read or written, said once until dismissed. */
        val trouble: PlaceTrouble? = null,
    ) : HomeUiState
}

class HomeViewModel(books: BookRepository, private val player: Player, private val positions: PositionStore) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(snapshots(books, player, positions), positions.trouble) { s, trouble ->
        when (val b = s.book) {
            BookState.Loading -> HomeUiState.Loading
            BookState.NoBook -> HomeUiState.NoBook
            is BookState.Unreadable -> HomeUiState.Unreadable(b.reason)
            is BookState.Ready -> HomeUiState.Ready(
                book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong == ReadAlong.READY),
                readBy = Format.readBy(b.book.readers),
                resume = resume(s.position, s.rulesBook ?: b.book.withoutTimings()),
                mini = miniPlayer(s.player, s.position),
                trouble = trouble,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeUiState.Loading)

    /**
     * The Continue card's Resume and Continue listening: the screens' Play, which goes through
     * the position rules (P17, P18, P24, P25); the screen then opens the player.
     */
    fun resume() = player.play()

    /** Home has said that the stored place could not be read. */
    fun dismissTrouble() = positions.dismissTrouble()

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
}
