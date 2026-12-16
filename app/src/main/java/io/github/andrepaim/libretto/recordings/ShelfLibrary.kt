package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.WaitReason
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.Storage
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.library.WorkSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import libretto.core.Position
import libretto.core.PositionRules

/**
 * The screens' [Library] over the recordings on the phone ([recordings]) and the [catalog]: the
 * real shelf, download states, sizes and whole-book progress, and the actions on them.
 *
 * The shelf keeps LibriVox ids and each recording's own description ([RecordingInfo]); nothing is
 * stored against the catalog's work id or rank. The work an entry belongs to is looked up in the
 * catalog when it is shown (again when the catalog changes); an entry the catalog no longer has
 * shows as a work of its own ([LONE]) and still plays what is downloaded.
 *
 * Opening a recording of the work of the one open now is switching recordings (position-rules.md
 * P31 to P35): [PositionRules.switchRecording] is given the open recording's place, with the
 * target's own stored audio place as its recording memory, and the result is stored under the
 * target. The place is kept per recording; the target's own stored place is always its latest, so
 * switching back (P34) finds it there.
 *
 * Every action runs in order, one after the other, in [scope].
 */
class ShelfLibrary(
    private val scope: CoroutineScope,
    private val recordings: RecordingLibrary,
    private val catalog: Catalog,
    /** The space left on the phone, for My books' storage line; null when not known. */
    private val freeBytes: () -> Long? = { null },
    /**
     * Called once a recording is open, when there is more to do than open it: start at [part]
     * (counted from 1) of the recording that was already open (P32), and play it once the player
     * has it ([play]). The container's [io.github.andrepaim.libretto.DefaultAppContainer.afterOpen].
     */
    private val afterOpen: (id: String, part: StartAt.Part?, play: Boolean) -> Unit = { _, _, _ -> },
) : Library {
    /** The catalog's work of each recording on the shelf, by LibriVox id; null: the catalog does not have it. */
    private val works = MutableStateFlow<Map<String, WorkDetail?>>(emptyMap())
    private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (a in actions) {
                try {
                    a()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One action that failed does not stop the ones after it.
                }
            }
        }
        // Looked up when shown, and again when the catalog changes (a refresh may regroup works).
        scope.launch {
            combine(recordings.shelf.map { items -> items.map { it.recording.id } }.distinctUntilChanged(), catalog.state.map { it.source to it.generation }.distinctUntilChanged(), ::Pair)
                .collect { (ids, _) -> works.value = ids.associateWith { catalog.workOf(it) } }
        }
    }

    override val shelf: StateFlow<List<ShelfEntry>> = combine(recordings.shelf, works, recordings.listing) { items, known, listing ->
        // The recording open in the player first, then the one played (or added) last.
        items.sortedWith(compareByDescending<ShelfItem> { it.open }.thenByDescending { maxOf(it.lastPlayedAt ?: 0, it.addedAt) })
            .map { entry(it, known[it.recording.id], listed = it.recording.id !in listing.unlisted) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val storage: StateFlow<Storage> = combine(recordings.storage, catalog.state.map { Triple(it.source, it.recordings, it.generation) }.distinctUntilChanged(), ::Pair)
        .map { (audio, _) -> Storage(audio.totalBytes, freeBytes(), catalog.bytesOnPhone()) }
        .stateIn(scope, SharingStarted.Eagerly, Storage(0, null))

    override val opened: StateFlow<String?> = recordings.open

    private fun run(action: suspend () -> Unit) {
        actions.trySend(action)
    }

    private fun onShelf(id: String) = recordings.shelf.value.any { it.recording.id == id }

    /** Puts [id] on the shelf from the catalog's description when it is not there; false when it cannot be. */
    private suspend fun ensure(id: String): Boolean {
        recordings.loaded.first { it }
        if (onShelf(id)) return true
        val info = catalog.recording(id) ?: return false
        recordings.add(info)
        recordings.shelf.first { s -> s.any { it.recording.id == id } }
        return true
    }

    override fun add(recording: RecordingSummary, work: WorkSummary) = run { ensure(recording.id) }

    override fun remove(recordingId: String) = run { recordings.remove(recordingId) }

    override fun download(recordingId: String) = run { if (ensure(recordingId)) recordings.startDownload(recordingId) }

    override fun pauseDownload(recordingId: String) = run { recordings.pauseDownload(recordingId) }

    override fun cancelDownload(recordingId: String) = run { recordings.cancelDownload(recordingId) }

    override fun answerMobileData(recordingId: String, allow: Boolean) = run { recordings.answerMobileData(recordingId, allow) }

    override fun deleteAudio(recordingId: String) = run { recordings.deleteAudio(recordingId) }

    override fun open(recording: RecordingSummary, work: WorkSummary, start: StartAt, play: Boolean) = run {
        val id = recording.id
        if (!ensure(id)) return@run
        val current = recordings.open.value
        if (current == id) {
            val part = start as? StartAt.Part
            if (part != null || play) afterOpen(id, part, play)
            return@run
        }
        val switching = current != null && !work.id.startsWith(LONE) && workIdOf(current) == work.id
        val arrival = when {
            switching -> switchTo(start)
            start is StartAt.Part -> section(start.part - 1, start.ms)
            else -> null
        }
        recordings.open(id, arrival)
        // The next action sees this recording open.
        recordings.opened.first { it?.id == id }
        if (play) afterOpen(id, null, true)
    }

    private suspend fun workIdOf(recordingId: String): String? =
        (works.value[recordingId] ?: catalog.workOf(recordingId))?.id

    companion object {
        /** The id of the work of a recording the catalog does not have: the recording alone. */
        const val LONE = "recording:"

        /**
         * P31 to P35: the place of the recording open before, with [to]'s own stored audio place
         * as its memory (its latest: P34), through the rules; then the part chosen, if one was (P32).
         */
        fun switchTo(start: StartAt) = Arrival { from, stored, to, now ->
            val source = from ?: Position()
            val own = stored?.audio?.takeIf { it.recording == to.recording }
            val memory = source.memory - to.recording + listOfNotNull(own?.let { to.recording to it })
            val switched = PositionRules.switchRecording(source.copy(memory = memory), to, now)
            // A part chosen: where the switch would have started no longer matters, nor what it says of it.
            if (start is StartAt.Part) PositionRules.chooseSection(switched.position, to, start.part - 1, now, start.ms) else switched
        }

        /** P32 without a switch: the recording starts at [ms] within part [file] (counted from 0). */
        fun section(file: Int, ms: Long = 0L) = Arrival { _, stored, to, now ->
            PositionRules.chooseSection(stored ?: Position(recording = to.recording), to, file, now, ms)
        }

        /** The shelf's entry for [item], of [work] (the catalog's, or null when it does not have it); [listed]: the catalog still lists it. */
        fun entry(item: ShelfItem, work: WorkDetail?, listed: Boolean = true): ShelfEntry {
            val info = item.recording
            // The row is the recording's: its one name and its cover, as Home's Continue card and the player show it.
            val w = (work?.summary ?: lone(info)).copy(title = info.title, coverKey = info.id)
            val inCatalog = work?.recordings?.firstOrNull { it.id == info.id }
            val place = item.place
            val listening = place?.audio?.takeIf { it.recording == info.id && it.file in info.parts.indices }
                ?.let { ListeningPlace(it.file + 1, info.parts[it.file].title, it.ms) }
            return ShelfEntry(
                recording = info.summary(w.id, if (info.prepared) Offers(readAlong = true) else Offers.AUDIO_ONLY)
                    .copy(mostListened = inCatalog?.mostListened == true),
                work = w,
                audio = audioOf(item.download),
                bytesOnPhone = item.bytesOnPhone,
                listening = listening,
                reading = place?.text?.let { t -> t.chapter?.title ?: t.quote.opening.takeIf { it.isNotBlank() }?.let { "“$it…”" } },
                bookPositionMs = item.progress.positionMs,
                finished = item.finished,
                lastOpenedAt = maxOf(item.lastPlayedAt ?: 0, item.addedAt),
                listed = listed,
                canStream = listed && info.addressed,
            )
        }

        /** The work of a recording the catalog does not have: the recording alone, as the shelf describes it. */
        fun lone(info: RecordingInfo) = WorkSummary(
            id = LONE + info.id, title = info.title, author = info.author,
            authorShort = info.authors.firstOrNull()?.substringAfterLast(' '),
            language = info.language ?: "", recordingCount = 1,
            shortestMs = info.durationMs, longestMs = info.durationMs,
            offers = if (info.prepared) Offers(readAlong = true) else Offers.AUDIO_ONLY, coverKey = info.id,
        )

        /** The download as the screens of the library word it. */
        fun audioOf(d: DownloadState): AudioOnPhone = when (d) {
            DownloadState.Checking -> AudioOnPhone.Checking
            DownloadState.NotDownloaded -> AudioOnPhone.Streams
            is DownloadState.Downloading -> AudioOnPhone.Downloading(d.filesDone, d.fileCount, d.bytesDone, d.bytesTotal)
            is DownloadState.Waiting -> AudioOnPhone.Waiting(d.reason == WaitReason.WIFI, d.filesDone, d.fileCount, d.bytesDone, d.bytesTotal)
            is DownloadState.AskMobileData -> AudioOnPhone.AskMobileData(d.bytesLeft, d.filesDone, d.fileCount)
            DownloadState.Downloaded -> AudioOnPhone.Downloaded
            is DownloadState.Partly -> when (val p = d.problem) {
                null -> AudioOnPhone.Paused(d.filesDone, d.fileCount, d.bytesDone, d.bytesTotal)
                else -> AudioOnPhone.Failed(problemOf(p), p.retryable, d.filesDone, d.fileCount)
            }
            is DownloadState.Failed -> AudioOnPhone.Failed(problemOf(d.problem), d.problem.retryable, 0, 0)
        }

        fun problemOf(p: DownloadProblem): AudioProblem = when (p) {
            is DownloadProblem.Connection, is DownloadProblem.ArchiveBusy -> AudioProblem.CONNECTION
            is DownloadProblem.ArchiveAnswered -> if (p.gone) AudioProblem.GONE else AudioProblem.CONNECTION
            is DownloadProblem.NoSpace -> AudioProblem.NO_SPACE
            is DownloadProblem.NoList, DownloadProblem.NoBook -> AudioProblem.NO_ADDRESS
            is DownloadProblem.NotTheAudio, is DownloadProblem.NotForThisRecording -> AudioProblem.NOT_THE_AUDIO
            is DownloadProblem.CannotSave, is DownloadProblem.ChangedOnPhone -> AudioProblem.OTHER
        }
    }
}

/** This recording as the screens of the library list it, as a recording of work [workId]. */
fun RecordingInfo.summary(workId: String, offers: Offers) = RecordingSummary(
    id = id, workId = workId, readers = readers, durationMs = durationMs, partCount = parts.size, sizeBytes = knownSizeBytes,
    offers = offers,
    partTitles = parts.mapIndexed { i, p -> p.title ?: "Part ${i + 1}" },
    partDurationsMs = parts.map { it.durationMs },
)
