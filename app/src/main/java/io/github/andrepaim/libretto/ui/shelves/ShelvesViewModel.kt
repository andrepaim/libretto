package io.github.andrepaim.libretto.ui.shelves

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.ShelfEntry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ShelvesUiState(
    val shelves: List<HomeShelf> = emptyList(),
    /** The shelf's entry of the recording open in the player: its work is what the Continue card opens. */
    val opened: ShelfEntry? = null,
    val continuing: List<ShelfEntry> = emptyList(),
)

/** Home's shelves from the catalog, and the shelf's entry of the recording open in the player. */
class ShelvesViewModel(catalog: Catalog, library: Library) : ViewModel() {
    val state: StateFlow<ShelvesUiState> = combine(catalog.shelves, library.shelf, library.opened) { shelves, shelf, opened ->
        val others = shelf.filter { it.inProgress && it.recording.id != opened }.sortedByDescending { it.lastOpenedAt }
        ShelvesUiState(shelves, shelf.firstOrNull { it.recording.id == opened }, others)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ShelvesUiState(catalog.shelves.value))
}
