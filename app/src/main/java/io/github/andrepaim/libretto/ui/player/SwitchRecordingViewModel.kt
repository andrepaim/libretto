package io.github.andrepaim.libretto.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.work.StartChooser
import io.github.andrepaim.libretto.ui.work.chooserFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A recording in the Switch recording sheet (walk-through 2, steps 2 and 7): what will carry over to it. */
data class SwitchOption(
    val recording: RecordingSummary,
    val name: String,
    val nowPlaying: Boolean,
    /** "Read-along ready · 2 h 27 min"; "Audio only · 2 h 19 min · several readers". */
    val line: String,
    /** What happens to the place: "Will continue from Part 2, 2:10", "You choose where it starts." */
    val carries: String?,
)

data class SwitchSheet(val options: List<SwitchOption>, val chooser: StartChooser? = null)

/**
 * Switch recording, from the player's overflow menu (walk-through 2; position-rules.md P31 to
 * P35): the other recordings of the open recording's work, as the catalog groups them now, what
 * carries over to each, and P32's chooser. The choice opens the recording through the library,
 * which works the place out by the rules and stores it under the recording chosen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SwitchRecordingViewModel(private val catalog: Catalog, private val library: Library) : ViewModel() {
    private val sheet = MutableStateFlow<SwitchSheet?>(null)

    /**
     * The work of the recording open now, as the catalog in use has it; null when none is open or
     * the catalog lacks it. Looked up again when another catalog is put in use (#165): at a start,
     * the recording may be open before the catalog is.
     */
    private val work: StateFlow<WorkDetail?> = combine(library.opened, catalog.state.map { it.generation to it.source }.distinctUntilChanged()) { id, _ -> id }
        .mapLatest { id -> id?.let { catalog.workOf(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The work has other recordings: the overflow menu offers Switch recording. */
    val canSwitch: StateFlow<Boolean> = flow { work.collect { emit((it?.recordings?.size ?: 0) > 1) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val switch: StateFlow<SwitchSheet?> = sheet

    private fun current(): ShelfEntry? = library.shelf.value.firstOrNull { it.recording.id == library.opened.value }

    /** The overflow menu's Switch recording: the work's recordings and what carries over to each. */
    fun openSwitch() {
        val id = library.opened.value ?: return
        viewModelScope.launch {
            val w = work.value?.takeIf { d -> d.recordings.any { it.id == id } } ?: catalog.workOf(id) ?: return@launch
            val entry = current() ?: return@launch
            sheet.value = SwitchSheet(w.recordings.map { option(it, entry, library.shelf.value) })
        }
    }

    /**
     * The person chose [recordingId]: with a place of its own (P34), read-along (P31) or one part
     * it opens at once; otherwise P32's chooser asks where it starts.
     */
    fun switchTo(recordingId: String) {
        val s = sheet.value ?: return
        val option = s.options.firstOrNull { it.recording.id == recordingId } ?: return
        if (option.nowPlaying) {
            sheet.value = null
            return
        }
        val current = current() ?: return
        val w = work.value ?: return
        val own = library.shelf.value.firstOrNull { it.recording.id == recordingId }?.listening
        val r = option.recording
        if (own != null || r.offers.readAlong || r.partCount == 1) {
            sheet.value = null
            library.open(r, w.summary)
        } else {
            sheet.value = s.copy(chooser = chooserFor(r, current.reading))
        }
    }

    /** P32: the part chosen is where the recording starts, and playback runs there (as the work page's chooser). */
    fun choose(start: StartAt) {
        val chooser = sheet.value?.chooser ?: return
        val w = work.value ?: return
        sheet.value = null
        library.open(chooser.recording, w.summary, start, play = true)
    }

    fun closeSwitch() {
        sheet.value = null
    }

    companion object {
        fun option(r: RecordingSummary, current: ShelfEntry, shelf: List<ShelfEntry>): SwitchOption {
            val now = r.id == current.recording.id
            val labels = r.offers.labels.joinToString(" · ") { LibraryWords.label(it) }
            val line = listOfNotNull(labels, Format.length(r.durationMs), "several readers".takeIf { !r.oneReader }).joinToString(" · ")
            val own = shelf.firstOrNull { it.recording.id == r.id }?.listening
            val carries = when {
                now -> own?.let { "Paused at ${it.partTitle ?: "Part ${it.part}"}, ${Format.clock(it.ms)} · kept if you come back" }
                Label.READ_ALONG_READY in r.offers.labels && current.reading != null -> "Will start at your reading place: ${current.reading}"
                own != null -> "Will continue from ${own.partTitle ?: "Part ${own.part}"}, ${Format.clock(own.ms)}"
                Label.READ_ALONG_READY in r.offers.labels -> "Starts at its beginning."
                r.partCount == 1 -> "Starts at its beginning."
                current.reading != null -> "Your reading place stays. This recording has no sentence timings, so you choose where it starts."
                else -> "Two readers’ times do not match, so you choose where it starts."
            }
            return SwitchOption(r, LibraryWords.readersName(r), now, line, carries)
        }
    }
}
