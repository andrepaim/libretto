package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PositionStore
import kotlinx.coroutines.flow.StateFlow

/**
 * The person's recordings on the phone, below the screens: the shelf, the one recording open in
 * the player, each recording's download, and what Libretto holds on the phone. Kept on the phone,
 * it survives a restart and a catalog that is missing or failed to refresh: the shelf keeps each
 * recording's own description ([RecordingInfo]).
 *
 * The screens of the open recording (Home's Continue card, the book page, the player, the reader,
 * the companion) keep using `AppContainer.books`, `positions` and `player`, which always speak of
 * the recording open here. Search, the home shelves, the work page and My books use this.
 */
interface Recordings {
    /** The person's recordings, in the order they were put on the shelf; empty until [loaded]. */
    val shelf: StateFlow<List<ShelfItem>>

    /** The LibriVox id of the recording open in the player, or null when none is. */
    val open: StateFlow<String?>

    /** What Libretto's audio holds on the phone. */
    val storage: StateFlow<AudioStorage>

    /** True once the shelf has been read (and alpha 2's files moved into place). */
    val loaded: StateFlow<Boolean>

    /**
     * Puts [recording] on the shelf, or brings its description up to date (a catalog refresh): its
     * place, its download and its dates stay.
     */
    fun add(recording: RecordingInfo)

    /**
     * Opens recording [id] (on the shelf) in the player: the place of the recording open now is
     * saved first, then [id] is loaded, paused, at its own stored place (P16). The playback
     * service, the lock screen and the notification follow.
     */
    fun open(id: String)

    /**
     * Takes [id] off the shelf, at the person's word: its audio is deleted with it; its place is
     * kept, so that putting it back resumes it. The open recording is closed first.
     */
    fun remove(id: String)

    /** The person says [id] is finished, or not. Playback reaching its end says so by itself. */
    fun setFinished(id: String, finished: Boolean)

    /** Starts or resumes [id]'s download, queued behind the others. Also "Try again". */
    fun startDownload(id: String)

    /** Stops [id]'s download, keeping what is on the phone (and the part under way) for the next start. */
    fun pauseDownload(id: String)

    /** Cancel: stops [id]'s download and deletes the part under way; the checked parts stay. */
    fun cancelDownload(id: String)

    /** Deletes [id]'s audio from the phone, stopping its playback first. Its place stays. */
    fun deleteAudio(id: String)

    /** The answer to the mobile-data question for [id] (position-rules.md, confirm 13). */
    fun answerMobileData(id: String, allow: Boolean)

    /** Peek at installed chapters without adding a recording or interrupting the one playing. */
    suspend fun preview(id: String): RecordingPreview? = null

    /** [id]'s download, as the book page shows it; NotDownloaded for a recording not on the shelf. */
    fun download(id: String): StateFlow<DownloadState>

    /** [id]'s parts, as the book page shows them. */
    fun parts(id: String): StateFlow<List<PartDownload>>
}

/** Only [linked] files have verified audio suitable for seeking by sentence. */
data class RecordingPreview(val book: BookState.Ready, val linked: Set<Int>)

/** One recording on the shelf as the screens show it. */
data class ShelfItem(
    val recording: RecordingInfo,
    val addedAt: Long,
    val lastPlayedAt: Long?,
    val finished: Boolean,
    val download: DownloadState,
    /** The bytes of its audio on the phone, finished parts and the one under way. */
    val bytesOnPhone: Long,
    val progress: Progress,
    /** It is the recording open in the player. */
    val open: Boolean,
    /** Its stored place (audio and text), or null when it has none. */
    val place: libretto.core.Position? = null,
)

/**
 * Whole-book progress: one figure for the whole recording, from its stored audio place and the
 * parts' lengths. A finished recording is at its end.
 */
data class Progress(val positionMs: Long, val durationMs: Long) {
    val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    companion object {
        /** From the stored audio place of [recording], when it is in this recording; 0 when there is none. */
        fun of(recording: RecordingInfo, place: libretto.core.AudioPlace?, finished: Boolean): Progress {
            val total = recording.durationMs
            if (finished) return Progress(total, total)
            val a = place?.takeIf { it.recording == recording.id && it.file in recording.parts.indices } ?: return Progress(0, total)
            val at = recording.parts.take(a.file).sumOf { it.durationMs } + a.ms.coerceAtMost(recording.parts[a.file].durationMs)
            return Progress(at, total)
        }
    }
}

/** What Libretto's audio holds on the phone: in all, and for each recording on the shelf. */
data class AudioStorage(val totalBytes: Long = 0, val byRecording: Map<String, Long> = emptyMap())

/**
 * The recording open in the player, as the container wires it: what the screens show of it
 * ([book]), its download and its stored place. [info] is its description on the shelf.
 */
class OpenRecording(
    val id: String,
    val info: RecordingInfo,
    val book: BookState,
    val downloads: Downloads,
    val positions: PositionStore,
)
