package io.github.andrepaim.libretto.ui.mybooks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.Storage
import io.github.andrepaim.libretto.library.fold
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.work.RecordingAction
import io.github.andrepaim.libretto.ui.work.act
import io.github.andrepaim.libretto.ui.work.actionsFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** My books' chips (home.html, "My books"). */
enum class MyBooksTab { IN_PROGRESS, DOWNLOADED, FINISHED }

data class ShelfRow(
    val entry: ShelfEntry,
    val placeLines: List<String>,
    val audioLine: String,
    /** The whole book's progress, 0 to 1. */
    val progress: Float,
    /** On the Downloaded chip: what can be done with its audio. */
    val actions: List<RecordingAction>,
)

data class MyBooksUiState(
    val tab: MyBooksTab = MyBooksTab.IN_PROGRESS,
    val rows: List<ShelfRow> = emptyList(),
    val storage: Storage = Storage(0),
    /** The words of "Search in my books", or null while that field is closed. */
    val filter: String? = null,
    /** Nothing on the shelf at all (not only under this chip). */
    val shelfEmpty: Boolean = true,
    /** Some audio on the phone cannot be downloaded again once deleted: its recording can no longer stream. */
    val someCannotComeBack: Boolean = false,
)

/**
 * My books: the person's recordings under three chips. In progress lists the ones started and not
 * finished, then the ones added and not started; Downloaded is storage management: what each holds
 * on the phone, its download, Delete audio, and the total Libretto holds; Finished.
 */
class MyBooksViewModel(private val library: Library) : ViewModel() {
    private val tab = MutableStateFlow(MyBooksTab.IN_PROGRESS)
    private val filter = MutableStateFlow<String?>(null)

    val state: StateFlow<MyBooksUiState> = combine(library.shelf, library.storage, tab, filter) { shelf, storage, t, f ->
        val words = f?.let { fold(it).split(' ').filter(String::isNotBlank) }.orEmpty()
        val matching = shelf.filter { e ->
            val hay = fold(listOfNotNull(e.work.title, e.work.author, e.recording.readers.joinToString(" ")).joinToString(" "))
            words.all { it in hay }
        }
        val chosen = when (t) {
            MyBooksTab.IN_PROGRESS -> matching.filter { it.inProgress } + matching.filter { !it.started && !it.finished }
            MyBooksTab.DOWNLOADED -> matching.filter { holdsAudio(it) }.sortedByDescending { it.bytesOnPhone }
            MyBooksTab.FINISHED -> matching.filter { it.finished }
        }
        MyBooksUiState(t, chosen.map(::row), storage, f, shelf.isEmpty(), someCannotComeBack = shelf.any { holdsAudio(it) && !it.canStream })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MyBooksUiState())

    fun select(t: MyBooksTab) {
        tab.value = t
    }

    /** Opens, changes or closes (null) "Search in my books". */
    fun setFilter(words: String?) {
        filter.value = words
    }

    fun act(recordingId: String, action: RecordingAction) {
        val e = library.shelf.value.firstOrNull { it.recording.id == recordingId } ?: return
        library.act(action, e.recording, e.work)
    }

    companion object {
        fun holdsAudio(e: ShelfEntry): Boolean =
            e.bytesOnPhone > 0 || e.audio == AudioOnPhone.Downloaded || e.audio is AudioOnPhone.Downloading || e.audio is AudioOnPhone.Waiting || e.audio is AudioOnPhone.AskMobileData

        fun row(e: ShelfEntry) = ShelfRow(
            entry = e,
            placeLines = LibraryWords.placeLines(e),
            audioLine = LibraryWords.audioLine(e),
            progress = if (e.finished) 1f else if (e.recording.durationMs > 0) e.bookPositionMs.toFloat() / e.recording.durationMs else 0f,
            actions = actionsFor(e).filter { it != RecordingAction.REMOVE },
        )
    }
}
