package io.github.andrepaim.libretto.data

import kotlinx.coroutines.flow.StateFlow
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.SaveReason

// The interfaces the screens' view models are fed by. The place is core's Position; the book is
// core's validated pack (InstalledBook). Download and playback are still fakes behind Downloads and
// Player (fake/); the real ones go behind the same interfaces without touching the screens.

/** The book that came with the build, and its download. */
interface BookRepository {
    val book: StateFlow<BookState>
    val download: StateFlow<DownloadState>

    /**
     * The book as the position rules see it now ([InstalledBook.rules]): its timing map, its text,
     * and which files are on the phone with the pack's checksums. Null until a book is ready.
     */
    val rulesBook: StateFlow<RulesBook?>

    /** Starts or resumes downloading every audio file, each checked against the pack's SHA-1. */
    fun startDownload()
}

/**
 * Downloading the book's audio files ([InstalledBook.files]: name, URL, size, SHA-1). This build has
 * only [io.github.andrepaim.libretto.fake.SimulatedDownloads].
 */
interface Downloads {
    val state: StateFlow<DownloadState>

    /**
     * What is on the phone, in listening order: the SHA-1 and size of each downloaded file as its
     * bytes were written (`Checksums.Sink`), or null where there is none yet. A file is linked when
     * this equals the pack's ([InstalledBook.linked]).
     */
    val onPhone: StateFlow<List<LocalFile?>>

    fun start(files: List<AudioFile>)
}

sealed interface DownloadState {
    data object NotDownloaded : DownloadState

    /**
     * [filesDone] files are downloaded and checked; the next one is under way. Bytes count the
     * whole recording.
     */
    data class Downloading(val filesDone: Int, val fileCount: Int, val bytesDone: Long, val bytesTotal: Long) : DownloadState

    /** Every file is on the phone and matches the pack. */
    data object Downloaded : DownloadState

    /** In words, for the book page: what went wrong and whether trying again can help. */
    data class Failed(val reason: String) : DownloadState
}

/** Playback of the book's audio files as one playlist. */
interface Player {
    val state: StateFlow<PlayerState>

    /** Makes [files] the playlist, positioned at [start] (its file and millisecond; or the first file at 0), paused. */
    fun load(files: List<AudioFile>, start: AudioPlace?)
    fun play()
    fun pause()

    /** Within the current file, clamped to it: −15 s and +30 s on the transport row. */
    fun seekBy(deltaMs: Long)
    fun seekTo(fileIndex: Int, positionMs: Long)
    fun skipToFile(fileIndex: Int)
    fun setSpeed(speed: Float)
}

data class PlayerState(
    /** False until [Player.load] has been given the book's files. */
    val loaded: Boolean = false,
    val isPlaying: Boolean = false,
    val fileIndex: Int = 0,
    val positionMs: Long = 0,
    /** Each file's length, in playlist order, so the screens can show the whole book's progress. */
    val fileDurationsMs: List<Long> = emptyList(),
    val speed: Float = 1f,
) {
    val fileDurationMs: Long get() = fileDurationsMs.getOrElse(fileIndex) { 0 }
    val bookPositionMs: Long get() = fileDurationsMs.take(fileIndex).sum() + positionMs
    val bookDurationMs: Long get() = fileDurationsMs.sum()
}

/**
 * The stored place of the one work: core's [Position] (docs/position-rules.md, "What is stored"),
 * moved only by core's `PositionRules`.
 */
interface PositionStore {
    /** The stored Position, or null when there is none (or until [loaded]). */
    val position: StateFlow<Position?>

    /** True once the stored Position has been read, or found missing or refused. */
    val loaded: StateFlow<Boolean>

    /** Keeps [position] at once and stores it; never on the caller's thread. */
    suspend fun save(position: Position)
}

/**
 * The save points of position-rules.md P4: pause, seek, a change of file, every 10 seconds of
 * playback, going to the background. Every one of them goes through [save].
 */
interface SavePoints {
    fun save(reason: SaveReason)
}
