package io.github.andrepaim.libretto.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StandInState
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.work.StartChooser
import io.github.andrepaim.libretto.ui.work.chooserFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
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
 * The player for a recording of the library that a stand-in plays (a made-up one): its state in
 * the player's terms, so that [PlayerScreen] draws it as it draws the build's book, and the switch
 * to another recording of the same work, as far as the screens go (position-rules.md P31 to P34).
 */
class LibraryPlayerViewModel(private val catalog: Catalog, private val library: Library) : ViewModel() {
    private val noStandIn = MutableStateFlow<StandInState?>(null)
    private val works = MutableStateFlow<Map<String, WorkDetail>>(emptyMap())
    private val sheet = MutableStateFlow<SwitchSheet?>(null)

    /** Null while no made-up recording is open. */
    val state: StateFlow<PlayerUiState.Ready?> = combine(library.opened, library.shelf, library.standIn?.state ?: noStandIn, works) { opened, shelf, playing, known ->
        val entry = shelf.firstOrNull { it.recording.id == opened && !it.playable } ?: return@combine null
        val s = playing?.takeIf { it.recordingId == entry.recording.id }
        if (known[entry.work.id] == null) load(entry.work.id)
        playerState(entry, s, (known[entry.work.id]?.recordings?.size ?: entry.work.recordingCount) > 1)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val switch: StateFlow<SwitchSheet?> = sheet

    private fun load(workId: String) = viewModelScope.launch {
        val w = catalog.work(workId) ?: return@launch
        works.value = works.value + (workId to w)
    }

    val actions = PlayerActions()

    fun togglePlay() = library.standIn?.togglePlay()
    fun back15() = library.standIn?.seekBy(-15_000)
    fun forward30() = library.standIn?.seekBy(30_000)
    fun seekToFraction(fraction: Float) = library.standIn?.seekTo(fraction)

    /** The overflow menu's Switch recording: the work's recordings and what carries over to each. */
    fun openSwitch() {
        val id = library.opened.value ?: return
        val entry = library.shelf.value.firstOrNull { it.recording.id == id } ?: return
        viewModelScope.launch {
            val w = works.value[entry.work.id] ?: catalog.work(entry.work.id)?.also { works.value = works.value + (it.id to it) } ?: return@launch
            sheet.value = SwitchSheet(w.recordings.map { option(it, entry, library.shelf.value) })
        }
    }

    /**
     * The person chose [recordingId]: with a place of its own (P34) or read-along (P31) it opens at
     * once; otherwise P32's chooser asks where it starts.
     */
    fun switchTo(recordingId: String) {
        val s = sheet.value ?: return
        val option = s.options.firstOrNull { it.recording.id == recordingId } ?: return
        if (option.nowPlaying) {
            sheet.value = null
            return
        }
        val current = library.shelf.value.firstOrNull { it.recording.id == library.opened.value }
        val own = library.shelf.value.firstOrNull { it.recording.id == recordingId }?.listening
        val r = option.recording
        if (own != null || r.offers.readAlong || r.partCount == 1) {
            sheet.value = null
            library.standIn?.pause()
            library.open(r, current?.work ?: return)
        } else {
            sheet.value = s.copy(chooser = chooserFor(r, current?.reading))
        }
    }

    fun choose(start: StartAt) {
        val chooser = sheet.value?.chooser ?: return
        val current = library.shelf.value.firstOrNull { it.recording.id == library.opened.value } ?: return
        sheet.value = null
        library.standIn?.pause()
        library.open(chooser.recording, current.work, start)
    }

    fun closeSwitch() {
        sheet.value = null
    }

    companion object {
        fun playerState(e: ShelfEntry, s: StandInState?, canSwitch: Boolean): PlayerUiState.Ready {
            val r = e.recording
            val part = (s?.part ?: e.listening?.part ?: 1).coerceIn(1, r.partCount.coerceAtLeast(1))
            val ms = s?.ms ?: e.listening?.ms ?: 0
            return PlayerUiState.Ready(
                book = BookCard(e.work.coverKey, e.work.title, e.work.author, e.work.offers.readAlong),
                readBy = "Read by " + LibraryWords.readersName(r),
                readAlong = ReadAlong.READY,
                partTitle = r.partTitles.getOrNull(part - 1) ?: "Part $part",
                partNumber = part,
                partCount = r.partCount,
                positionMs = ms,
                partDurationMs = r.partDurationsMs.getOrElse(part - 1) { 0 },
                bookPositionMs = r.partDurationsMs.take(part - 1).sum() + ms,
                bookDurationMs = r.durationMs,
                isPlaying = s?.isPlaying == true,
                speed = 1f,
                download = if (e.audio == AudioOnPhone.Downloaded) DownloadState.Downloaded else DownloadState.NotDownloaded,
                skipNotices = false,
                offers = r.offers,
                streaming = e.audio != AudioOnPhone.Downloaded,
                canSwitch = canSwitch,
            )
        }

        fun option(r: RecordingSummary, current: ShelfEntry, shelf: List<ShelfEntry>): SwitchOption {
            val now = r.id == current.recording.id
            val labels = r.offers.labels.joinToString(" · ") { LibraryWords.label(it) }
            val line = listOfNotNull(labels, Format.length(r.durationMs), "several readers".takeIf { !r.oneReader }).joinToString(" · ")
            val own = shelf.firstOrNull { it.recording.id == r.id }?.listening
            val carries = when {
                now -> own?.let { "Paused at ${it.partTitle ?: "Part ${it.part}"}, ${Format.clock(it.ms)} · kept if you come back" }
                own != null -> "Will continue from ${own.partTitle ?: "Part ${own.part}"}, ${Format.clock(own.ms)}"
                Label.READ_ALONG_READY in r.offers.labels -> "Starts at its beginning: this build has no text for it."
                r.partCount == 1 -> "Starts at its beginning."
                current.reading != null -> "Your reading place stays. This recording has no sentence timings, so you choose where it starts."
                else -> "Two readers’ times do not match, so you choose where it starts."
            }
            return SwitchOption(r, LibraryWords.readersName(r), now, line, carries)
        }
    }
}
