package io.github.andrepaim.libretto.library

import kotlinx.coroutines.flow.StateFlow

// The person's shelf as the screens need it (home.html "My books", book.html, player.html, the
// walk-throughs 2 and 3): the recordings put on it, their audio on the phone, their places and
// progress, and the one recording open in the player. In the app it is recordings/ShelfLibrary,
// over the recordings on the phone (recordings/RecordingLibrary) and the catalog; the made-up shelf
// of fake/ (FakeLibrary) stands in for it in the tests of the screens.

/** A recording's audio on the phone. Parts are counted from 1 in [partsDone] of [partCount]. */
sealed interface AudioOnPhone {
    /** At launch, until the files on the phone have been looked at once. */
    data object Checking : AudioOnPhone

    /** Nothing is downloaded: it plays by streaming. */
    data object Streams : AudioOnPhone

    data class Downloading(val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    /** Started, and waiting for Wi-Fi or for a network. */
    data class Waiting(val forWifi: Boolean, val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    /** On mobile data, and this recording was never asked about (position-rules.md, confirm 13): the question, asked once per recording. */
    data class AskMobileData(val bytesLeft: Long, val partsDone: Int, val partCount: Int) : AudioOnPhone

    /** Paused by the person; what is downloaded and checked stays. */
    data class Paused(val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    data object Downloaded : AudioOnPhone

    /** Stopped by a problem; [retryable] says whether trying again can help. The parts done stay. */
    data class Failed(val problem: AudioProblem, val retryable: Boolean, val partsDone: Int, val partCount: Int) : AudioOnPhone
}

enum class AudioProblem {
    CONNECTION,
    NO_SPACE,
    GONE,

    /** The address of a part is not known (a recording the catalog describes without them, or a build without `recording.json`). */
    NO_ADDRESS,

    /** The archive's file is not the one the read-along was prepared from; nothing of it was kept. */
    NOT_THE_AUDIO,
    OTHER,
}

/** The audio place as the screens write it: the part (counted from 1), its LibriVox title, and the time in it. */
data class ListeningPlace(val part: Int, val partTitle: String?, val ms: Long)

/**
 * One recording on the person's shelf. A shelf holds recordings, not works, and each keeps its own
 * place; [work] is the work the catalog groups it under now (looked up when shown, never stored),
 * or a work of this recording alone when the catalog no longer has it.
 */
data class ShelfEntry(
    val recording: RecordingSummary,
    val work: WorkSummary,
    val audio: AudioOnPhone,
    /** What its audio takes on the phone now. */
    val bytesOnPhone: Long,
    /** This recording's audio place, or null when it was never played. */
    val listening: ListeningPlace?,
    /** Its text place, as its chapter ("Letter 2"), when there is one. */
    val reading: String? = null,
    /** Where it is in the whole book, for the one progress line (proposal.md section 6, "Listen"). */
    val bookPositionMs: Long = 0,
    val finished: Boolean = false,
    /** When it was last played or opened (wall clock), 0 never; the shelf is ordered by it. */
    val lastOpenedAt: Long = 0,
    /**
     * False when the catalog no longer lists it (docs/formats.md section 15): it stays here, plays
     * what is downloaded, and neither streams nor downloads.
     */
    val listed: Boolean = true,
    /** A part not on the phone can stream: it is listed and every part's address is known. */
    val canStream: Boolean = true,
) {
    val started: Boolean get() = listening != null || reading != null
    val inProgress: Boolean get() = started && !finished
    val leftMs: Long get() = (recording.durationMs - bookPositionMs).coerceAtLeast(0)
}

/**
 * What Libretto holds on the phone, for storage management: [totalBytes] is the downloaded audio
 * of every recording (finished parts and the one under way), what Delete audio gives back;
 * [catalogBytes] the catalog on the phone, when known; [freeBytes] the space left on the phone.
 */
data class Storage(val totalBytes: Long, val freeBytes: Long? = null, val catalogBytes: Long? = null)

/** Where an opened recording starts (position-rules.md P32: the person picks a part when nothing carries over). */
sealed interface StartAt {
    /** Its own place, or its start when it has none. */
    data object Resume : StartAt

    /** Part [part], counted from 1, with an optional in-file chapter offset. */
    data class Part(val part: Int, val ms: Long = 0L) : StartAt {
        init { require(part > 0 && ms >= 0) }
    }
}

interface Library {
    /** The person's recordings, most recently opened first. */
    val shelf: StateFlow<List<ShelfEntry>>

    /** What Libretto holds on the phone: the downloaded audio, and the catalog on a line of its own. */
    val storage: StateFlow<Storage>

    /** The id of the recording open in the player, or null. One at a time. */
    val opened: StateFlow<String?>

    /** Puts [recording] on the shelf; nothing is downloaded. */
    fun add(recording: RecordingSummary, work: WorkSummary)

    /** Takes it off the shelf and deletes its audio; the work's place stays. */
    fun remove(recordingId: String)

    /** Starts or continues the download of every part, each checked. Also "Try again". Adds it to the shelf. */
    fun download(recordingId: String)

    fun pauseDownload(recordingId: String)

    /** Cancel: stops the download and deletes the part under way; the parts downloaded and checked stay. */
    fun cancelDownload(recordingId: String)

    /** The answer to [AudioOnPhone.AskMobileData] for this recording (position-rules.md, confirm 13). */
    fun answerMobileData(recordingId: String, allow: Boolean)

    /** Deletes its audio from the phone; it stays on the shelf and streams. */
    fun deleteAudio(recordingId: String)

    /**
     * Opens [recording] in the player, at its own stored place, or at [start]: the one recording
     * the player has. Puts it on the shelf if it is not there. When the recording open before is
     * another recording of the same [work], this is switching recordings (position-rules.md P31 to
     * P35): the place is worked out from the one open before. A part chosen for the recording
     * already open moves it there (P32). It waits paused unless [play] (the work page's Play and
     * Resume), which plays it through the rules once the player has it. The screen then shows the
     * player.
     */
    fun open(recording: RecordingSummary, work: WorkSummary, start: StartAt = StartAt.Resume, play: Boolean = false)
}
