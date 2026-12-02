package io.github.andrepaim.libretto.ui.shelves

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StandInState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The recording open in the player when a [Library.standIn] plays it (a made-up one), as Home's
 * Continue card and the mini player show it; [isPlaying] is the stand-in's.
 */
data class OpenedOnShelf(val entry: ShelfEntry, val isPlaying: Boolean)

data class ShelvesUiState(
    val shelves: List<HomeShelf> = emptyList(),
    /** Shown on Home in place of the build's book when it was opened after it. */
    val opened: OpenedOnShelf? = null,
)

/** Home's shelves from the catalog, and the made-up recording open in the player, if any. */
class ShelvesViewModel(catalog: Catalog, private val library: Library) : ViewModel() {
    private val noStandIn = MutableStateFlow<StandInState?>(null)

    val state: StateFlow<ShelvesUiState> = combine(catalog.shelves, library.shelf, library.opened, library.standIn?.state ?: noStandIn) { shelves, shelf, opened, playing ->
        val entry = shelf.firstOrNull { it.recording.id == opened && !it.playable }
        ShelvesUiState(shelves, entry?.let { OpenedOnShelf(it, playing?.recordingId == it.recording.id && playing.isPlaying) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ShelvesUiState(catalog.shelves.value))

    fun togglePlay() = library.standIn?.togglePlay()
}
