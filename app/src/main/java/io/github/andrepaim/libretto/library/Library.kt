package io.github.andrepaim.libretto.library

import kotlinx.coroutines.flow.StateFlow

// The person's shelf as the screens need it (home.html "My books", book.html, player.html, the
// walk-throughs 2 and 3): the recordings put on it, their audio on the phone, their places and
// progress, and the one recording open in the player. In the first build of Phase 4 it is the
// made-up shelf of fake/ (FakeLibrary); the app's library (data/, download/, playback/) takes its
// place behind this interface.

/** A recording's audio on the phone. Parts are counted from 1 in [partsDone] of [partCount]. */
sealed interface AudioOnPhone {
    /** Nothing is downloaded: it plays by streaming. */
    data object Streams : AudioOnPhone

    data class Downloading(val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    /** Started, and waiting for Wi-Fi or for a network. */
    data class Waiting(val forWifi: Boolean, val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    /** Paused by the person; what is downloaded and checked stays. */
    data class Paused(val partsDone: Int, val partCount: Int, val bytesDone: Long, val bytesTotal: Long) : AudioOnPhone

    data object Downloaded : AudioOnPhone

    /** Stopped by a problem; [retryable] says whether trying again can help. The parts done stay. */
    data class Failed(val problem: AudioProblem, val retryable: Boolean, val partsDone: Int, val partCount: Int) : AudioOnPhone
}

enum class AudioProblem { CONNECTION, NO_SPACE, GONE, OTHER }

/** The audio place as the screens write it: the part (counted from 1), its LibriVox title, and the time in it. */
data class ListeningPlace(val part: Int, val partTitle: String?, val ms: Long)

/**
 * One recording on the person's shelf. A shelf holds recordings, not works; the place is per work
 * (position-rules.md), so [reading] is the work's text place when there is one.
 */
data class ShelfEntry(
    val recording: RecordingSummary,
    val work: WorkSummary,
    val audio: AudioOnPhone,
    /** What its audio takes on the phone now. */
    val bytesOnPhone: Long,
    /** This recording's audio place, or null when it was never played. */
    val listening: ListeningPlace?,
    /** The work's text place, as its chapter ("Letter 2"), when there is one. */
    val reading: String? = null,
    /** Where it is in the whole book, for the one progress line (proposal.md section 6, "Listen"). */
    val bookPositionMs: Long = 0,
    val finished: Boolean = false,
    /** When it was last played or opened (wall clock), 0 never; the shelf is ordered by it. */
    val lastOpenedAt: Long = 0,
    /**
     * False for a recording of the made-up catalog: the app's player cannot play it, and a
     * [Library.standIn] plays it instead. True for the recording the build carries.
     */
    val playable: Boolean = false,
) {
    val started: Boolean get() = listening != null || reading != null
    val inProgress: Boolean get() = started && !finished
    val leftMs: Long get() = (recording.durationMs - bookPositionMs).coerceAtLeast(0)
}

/** What Libretto holds on the phone, for storage management. */
data class Storage(val totalBytes: Long, val freeBytes: Long? = null)

/** Where an opened recording starts (position-rules.md P32: the person picks a part when nothing carries over). */
sealed interface StartAt {
    /** Its own place, or its start when it has none. */
    data object Resume : StartAt

    /** The start of part [part], counted from 1. */
    data class Part(val part: Int) : StartAt
}

interface Library {
    /** The person's recordings, most recently opened first. */
    val shelf: StateFlow<List<ShelfEntry>>

    /** What Libretto holds on the phone in all: audio, catalog, prepared editions. */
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

    /** Deletes its audio from the phone; it stays on the shelf and streams. Also "Cancel" of a download. */
    fun deleteAudio(recordingId: String)

    /**
     * Opens [recording] in the player, paused, at [start]: the one recording the player has.
     * Puts it on the shelf if it is not there. The screen then shows the player.
     */
    fun open(recording: RecordingSummary, work: WorkSummary, start: StartAt = StartAt.Resume)

    /**
     * Plays an opened recording the app's player cannot play (a made-up one): null when the app's
     * own player plays every recording, as it will once the library is joined.
     */
    val standIn: StandInPlayer? get() = null
}

/** A player for made-up recordings, so that the screens can be seen working before the library exists. */
interface StandInPlayer {
    val state: StateFlow<StandInState?>
    fun togglePlay()
    fun seekBy(deltaMs: Long)

    /** To [fraction] of the current part. */
    fun seekTo(fraction: Float)
    fun pause()
}

data class StandInState(val recordingId: String, val part: Int, val ms: Long, val isPlaying: Boolean)
