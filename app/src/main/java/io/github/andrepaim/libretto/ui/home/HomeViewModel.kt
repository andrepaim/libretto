package io.github.andrepaim.libretto.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.PlaceTrouble
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.library.Offers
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
import libretto.core.ResumeButton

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
        /**
         * What the recording offers when it is not read-along ready (an audio-only recording of the
         * library): the card then has no Read and says why. Null for a read-along recording.
         */
        val offers: Offers? = null,
        /** The Continue card's buttons, main first ([continueButtons]); none without the card. */
        val buttons: List<CardButton> = continueButtons(resume, playing = false, readable = offers == null),
    ) : HomeUiState
}

/** A button of the Continue card. */
enum class CardButton { RESUME, CONTINUE_LISTENING, CONTINUE_READING, READ, PAUSE }

/**
 * The Continue card's buttons for [resume] (position-rules.md P1 to P3): the main button, then the
 * other place's button, or Read beside Resume (P1). While the book is [playing] there is nothing to
 * resume, so the button that would start the audio pauses it; the reading button stays. A
 * recording that is not [readable] (audio only) has no reading button.
 */
fun continueButtons(resume: Resume?, playing: Boolean, readable: Boolean = true): List<CardButton> {
    resume ?: return emptyList()
    if (!readable) return listOf(if (playing) CardButton.PAUSE else if (resume.listening != null && resume.reading != null) CardButton.CONTINUE_LISTENING else CardButton.RESUME)
    fun of(b: ResumeButton) = when (b) {
        ResumeButton.RESUME -> if (playing) CardButton.PAUSE else CardButton.RESUME
        ResumeButton.CONTINUE_LISTENING -> if (playing) CardButton.PAUSE else CardButton.CONTINUE_LISTENING
        ResumeButton.CONTINUE_READING -> CardButton.CONTINUE_READING
    }
    val second = resume.second?.let(::of) ?: CardButton.READ.takeIf { resume.onePlace }
    return listOfNotNull(of(resume.main), second)
}

class HomeViewModel(books: BookRepository, private val player: Player, private val positions: PositionStore) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(snapshots(books, player, positions), positions.trouble) { s, trouble ->
        when (val b = s.book) {
            BookState.Loading -> HomeUiState.Loading
            BookState.NoBook -> HomeUiState.NoBook
            is BookState.Unreadable -> HomeUiState.Unreadable(b.reason)
            is BookState.Ready -> resume(s.position, s.rulesBook ?: b.book.withoutTimings()).let { resume ->
                val offers = Offers.AUDIO_ONLY.takeIf { b.book.readAlong == ReadAlong.AUDIO_ONLY }
                HomeUiState.Ready(
                    book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong != ReadAlong.AUDIO_ONLY),
                    readBy = Format.readBy(b.book.readers),
                    resume = resume,
                    mini = miniPlayer(s.player, s.position),
                    trouble = trouble,
                    offers = offers,
                    buttons = continueButtons(resume, playing = s.player.isPlaying, readable = offers == null),
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeUiState.Loading)

    /**
     * The Continue card's Resume and Continue listening: the screens' Play, which goes through
     * the position rules (P17, P18, P24, P25); the screen then opens the player.
     */
    fun resume() = player.play()

    /** The Continue card's Pause, while the book plays. */
    fun pause() = player.pause()

    /** Home has said that the stored place could not be read. */
    fun dismissTrouble() = positions.dismissTrouble()

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
}
