package io.github.andrepaim.libretto.data

import kotlinx.coroutines.flow.StateFlow

// The three interfaces the screens' view models are fed by. This build has fakes behind them
// (fake/); the next step puts the real download, Media3 playback and stored position behind the
// same interfaces without touching the screens.

/** The book that came with the build, and its download. */
interface BookRepository {
    val book: StateFlow<BookState>
    val download: StateFlow<DownloadState>

    /** Starts or resumes downloading every audio file, each checked against the pack's SHA-1. */
    fun startDownload()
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

    /** Makes [files] the playlist, positioned at [start] (or the first file at 0), paused. */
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
 * The stored place of the one work (docs/position-rules.md, "What is stored"). Only the parts the
 * screens show are here; the rules that move it are the `core` module's, and its own type is
 * expected to replace [Position] when it lands.
 */
interface PositionStore {
    val position: StateFlow<Position?>
    suspend fun save(position: Position)
}

data class Position(
    val audio: AudioPlace?,
    val text: TextPlace?,
    /** Which of the two was set last, and by what. */
    val lastSet: PlaceKind,
    val setBy: SetBy,
    val setAtMillis: Long,
)

/** A file of the recording by its index and checksum, and milliseconds into it. */
data class AudioPlace(val fileIndex: Int, val fileSha1: String, val positionMs: Long)

/** A sentence of an edition version, and its opening words for the Continue card. */
data class TextPlace(val textSha256: String, val importer: String, val sentenceId: Int, val quote: String)

enum class PlaceKind { AUDIO, TEXT }

enum class SetBy { LISTENING, READING, SWITCHING_RECORDING, UPDATE }
