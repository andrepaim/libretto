package io.github.andrepaim.libretto.ui.work

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.ui.library.LibraryWords
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/** What can be done with one recording on the work page and in My books. */
enum class RecordingAction {
    ADD, REMOVE, DOWNLOAD, PAUSE, CONTINUE, TRY_AGAIN, CANCEL, DELETE_AUDIO,

    /** The mobile-data question's answers (position-rules.md, confirm 13); Use mobile data is also offered while waiting for Wi-Fi. */
    USE_MOBILE_DATA, WAIT_FOR_WIFI,
}

/** The actions for a recording with [entry] on the shelf (null: not on it). */
fun actionsFor(entry: ShelfEntry?): List<RecordingAction> {
    entry ?: return listOf(RecordingAction.ADD, RecordingAction.DOWNLOAD)
    // Without the parts' addresses (no longer listed, or never known) a download can only fail.
    if (!entry.canStream) {
        val some = when (val a = entry.audio) {
            is AudioOnPhone.Paused -> a.partsDone > 0
            is AudioOnPhone.Failed -> a.partsDone > 0
            is AudioOnPhone.Downloading -> a.partsDone > 0
            is AudioOnPhone.Waiting -> a.partsDone > 0
            is AudioOnPhone.AskMobileData -> a.partsDone > 0
            AudioOnPhone.Downloaded -> true
            AudioOnPhone.Checking, AudioOnPhone.Streams -> false
        }
        return listOfNotNull(RecordingAction.DELETE_AUDIO.takeIf { some }, RecordingAction.REMOVE)
    }
    val download = when (val a = entry.audio) {
        AudioOnPhone.Checking -> emptyList()
        AudioOnPhone.Streams -> listOf(RecordingAction.DOWNLOAD)
        is AudioOnPhone.AskMobileData -> listOf(RecordingAction.USE_MOBILE_DATA, RecordingAction.WAIT_FOR_WIFI)
        is AudioOnPhone.Waiting -> listOfNotNull(RecordingAction.USE_MOBILE_DATA.takeIf { a.forWifi }, RecordingAction.PAUSE, RecordingAction.CANCEL)
        is AudioOnPhone.Downloading -> listOf(RecordingAction.PAUSE, RecordingAction.CANCEL)
        is AudioOnPhone.Paused -> listOfNotNull(RecordingAction.CONTINUE, RecordingAction.DELETE_AUDIO.takeIf { a.partsDone > 0 })
        AudioOnPhone.Downloaded -> listOf(RecordingAction.DELETE_AUDIO)
        is AudioOnPhone.Failed -> listOfNotNull(RecordingAction.TRY_AGAIN.takeIf { a.retryable }, RecordingAction.DELETE_AUDIO.takeIf { a.partsDone > 0 })
    }
    return download + RecordingAction.REMOVE
}

/** Does [action] to [recording] (of [work]) on [library]. */
fun Library.act(action: RecordingAction, recording: RecordingSummary, work: io.github.andrepaim.libretto.library.WorkSummary) = when (action) {
    RecordingAction.ADD -> add(recording, work)
    RecordingAction.REMOVE -> remove(recording.id)
    RecordingAction.DOWNLOAD, RecordingAction.CONTINUE, RecordingAction.TRY_AGAIN -> download(recording.id)
    RecordingAction.PAUSE -> pauseDownload(recording.id)
    RecordingAction.CANCEL -> cancelDownload(recording.id)
    RecordingAction.DELETE_AUDIO -> deleteAudio(recording.id)
    RecordingAction.USE_MOBILE_DATA -> answerMobileData(recording.id, true)
    RecordingAction.WAIT_FOR_WIFI -> answerMobileData(recording.id, false)
}

/** Leave an active transfer alone. Once all audio is present only the text is missing. */
val RecordingRow.canComplete: Boolean
    get() = actions.any { it == RecordingAction.DOWNLOAD || it == RecordingAction.CONTINUE || it == RecordingAction.TRY_AGAIN }

data class RecordingRow(
    val recording: RecordingSummary,
    /** Its entry on the person's shelf, or null when it is not on it. */
    val entry: ShelfEntry?,
    val selected: Boolean,
    val labels: List<Label>,
    /** The plain line under a label that could mislead. */
    val note: String?,
    val actions: List<RecordingAction>,
)

/**
 * P32's section chooser: "Where should Reader B start?", the parts by their LibriVox titles, and
 * the reading place for reference.
 */
data class StartChooser(val recording: RecordingSummary, val readerName: String, val readingPlace: String?, val parts: List<ChooserPart>)

data class ChooserPart(val part: Int, val title: String, val durationMs: Long)

fun chooserFor(recording: RecordingSummary, readingPlace: String?) = StartChooser(
    recording, LibraryWords.readersName(recording), readingPlace,
    recording.partTitles.mapIndexed { i, t -> ChooserPart(i + 1, t, recording.partDurationsMs.getOrElse(i) { 0 }) },
)

enum class WorkPrimary { PLAY, RESUME }

sealed interface WorkUiState {
    data object Loading : WorkUiState

    /** The catalog no longer has this work. */
    data object Gone : WorkUiState

    data class Ready(
        val work: WorkDetail,
        val rows: List<RecordingRow>,
        /** The work's place ("Reader A · Part 1 · 1:41", or its two places), from the recording played last. */
        val place: List<String>,
        val primary: WorkPrimary,
        val chooser: StartChooser? = null,
    ) : WorkUiState {
        val selected: RecordingRow get() = rows.firstOrNull { it.selected } ?: rows.first()

        /** Read beside Play: the recording chosen has its text on the phone (read-along ready). */
        val canRead: Boolean get() = (selected.entry?.recording ?: selected.recording).offers.readAlong
    }
}

/**
 * The work page (design/mockups/screens/book.html, walk-through 3 step 1): the work, its place, its
 * recordings each with reader, length and labels and what can be done with it, Play or Resume for
 * the recording chosen, Read for a read-along ready one, and P32's chooser when the person moves
 * to a recording that cannot start at the place. The one book page: the build's own recording is
 * shown here among the others of its work. A work the catalog no longer has is shown from the
 * shelf's entries of it alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkViewModel(private val catalog: Catalog, private val library: Library) : ViewModel() {
    private val workId = MutableStateFlow<String?>(null)
    private val chosen = MutableStateFlow<String?>(null)
    private val chooser = MutableStateFlow<StartChooser?>(null)

    /** The work, looked up again when the catalog changes over (the full catalog taken in, a refresh). */
    private val detail = combine(workId, catalog.state.map { Triple(it.source, it.recordings, it.generation) }.distinctUntilChanged(), ::Pair)
        .flatMapLatest { (id, _) -> if (id == null) flowOf<Loaded?>(null) else flow<Loaded?> { emit(Loaded(id, catalog.work(id) ?: fromShelf(id))) } }

    /** A work the catalog does not have (a shelf entry's recording it no longer lists): its entries alone. */
    private fun fromShelf(id: String): WorkDetail? {
        val mine = library.shelf.value.filter { it.work.id == id }
        val w = mine.firstOrNull()?.work ?: return null
        return WorkDetail(w, w.author, null, mine.map { it.recording })
    }

    private data class Loaded(val id: String, val work: WorkDetail?)

    val state: StateFlow<WorkUiState> = combine(detail, library.shelf, chosen, chooser, library.opened) { loaded, shelf, chosenId, ask, open ->
        when {
            loaded == null -> WorkUiState.Loading
            loaded.work == null -> WorkUiState.Gone
            else -> ready(loaded.work, shelf, chosenId, ask, open)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, WorkUiState.Loading)

    private fun ready(work: WorkDetail, shelf: List<ShelfEntry>, chosenId: String?, ask: StartChooser?, open: String?): WorkUiState.Ready {
        val mine = shelf.filter { it.recording.workId == work.id || it.work.id == work.id }
        // The recording open in the player is the one played last, even before it has saved a place
        // of its own by listening (just switched to: P5, the audio place is now its own).
        // Only the work's own recordings: the shelf may still put one in this work that a new catalog has moved out of it.
        val started = mine.filter { e -> e.started && work.recordings.any { it.id == e.recording.id } }
        val last = started.firstOrNull { it.recording.id == open } ?: started.maxByOrNull { it.lastOpenedAt }
        val selectedId = chosenId?.takeIf { id -> work.recordings.any { it.id == id } }
            ?: last?.recording?.id
            ?: work.recordings.firstOrNull { it.offers.readAlong }?.id
            ?: work.summary.availableIds.firstOrNull()
            ?: work.recordings.first().id
        val rows = work.recordings.map { r ->
            val entry = mine.firstOrNull { it.recording.id == r.id }
            RecordingRow(r, entry, r.id == selectedId, r.offers.labels, LibraryWords.offerNote(r.offers), actionsFor(entry))
        }
        val selected = rows.firstOrNull { it.selected } ?: rows.first()
        return WorkUiState.Ready(
            work = work,
            rows = rows,
            place = last?.let { LibraryWords.placeLines(it) } ?: emptyList(),
            primary = if (selected.entry?.listening != null) WorkPrimary.RESUME else WorkPrimary.PLAY,
            chooser = ask,
        )
    }

    /** Shows the work [id]; the recording chosen goes back to the one played last. */
    fun show(id: String) {
        if (workId.value != id) {
            chosen.value = null
            chooser.value = null
        }
        workId.value = id
    }

    fun select(recordingId: String) {
        chosen.value = recordingId
    }

    /**
     * Play or Resume the chosen recording: it is opened and plays. True when it is open in the player now; false when the
     * person must first choose where it starts (P32: it has no place of its own and no timings,
     * and the work's place is in another recording).
     */
    fun primary(): Boolean {
        val s = state.value as? WorkUiState.Ready ?: return false
        val row = s.selected
        val r = row.recording
        val elsewhere = s.rows.any { it !== row && it.entry?.started == true }
        if (row.entry?.listening == null && !r.offers.readAlong && elsewhere && r.partCount > 1) {
            val reading = s.rows.firstNotNullOfOrNull { it.entry?.reading }
            chooser.value = chooserFor(r, reading)
            return false
        }
        library.open(r, s.work.summary, play = true)
        return true
    }

    /** Read: the chosen recording, read-along ready, is opened (at its place) and the screen shows the reader. False when it cannot be read. */
    fun read(): Boolean {
        val s = state.value as? WorkUiState.Ready ?: return false
        if (!s.canRead) return false
        library.open(s.selected.recording, s.work.summary)
        return true
    }

    /** The chooser's answer: the recording opens at [start] and plays (it was asked for by Play); the screen then shows the player. */
    fun choose(start: StartAt) {
        val s = state.value as? WorkUiState.Ready ?: return
        val r = chooser.value?.recording ?: return
        chooser.value = null
        library.open(r, s.work.summary, start, play = true)
    }

    fun dismissChooser() {
        chooser.value = null
    }

    fun act(recordingId: String, action: RecordingAction) {
        val s = state.value as? WorkUiState.Ready ?: return
        val r = s.rows.firstOrNull { it.recording.id == recordingId }?.recording ?: return
        library.act(action, r, s.work.summary)
    }
}
