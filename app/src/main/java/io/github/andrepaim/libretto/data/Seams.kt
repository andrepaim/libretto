package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.SkippedNotice
import io.github.andrepaim.libretto.playback.SleepStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.Notice
import libretto.core.PackFit
import libretto.core.Position
import libretto.core.SaveReason

// The interfaces the screens' view models are fed by. The place is core's Position; the book is
// core's validated pack (InstalledBook), or an audio-only recording's description. In the app the
// download is download/AudioDownloads and the player is playback/ServicePlayer, both behind these
// interfaces (AppContainer), which speak of the recording open in the player (library/); the fakes
// in fake/ stand in for them in the JVM and instrumented tests.
//
// Members added after the first build have defaults, so that a stand-in written for the first
// shape still compiles.

/** The open recording's book (prepared or audio only) and its download; in the app, `data/OpenBook`. */
interface BookRepository {
    val book: StateFlow<BookState>
    val download: StateFlow<DownloadState>

    /**
     * The book as the position rules see it now ([InstalledBook.rules]): its timing map, its text,
     * and which files are on the phone with the pack's checksums. Null until a book is ready.
     */
    val rulesBook: StateFlow<RulesBook?>

    /** Each part's download, in listening order; empty until the files on the phone have been looked at. */
    val parts: StateFlow<List<PartDownload>> get() = NO_PARTS

    /** The parts (counted from 0) played from their address rather than from the phone. */
    val streaming: StateFlow<Set<Int>> get() = NO_STREAMING

    /** Starts or resumes downloading every audio file, each checked against the pack's SHA-1. Also "Try again". */
    fun startDownload()

    /** Stops the download; what is downloaded and checked stays, and the next start continues. */
    fun pauseDownload() {}

    /** The answer to [DownloadState.AskMobileData], kept for the book (position-rules.md, confirm 13). */
    fun answerMobileData(allow: Boolean) {}

    /** Stops playback, stops the download and deletes the book's audio from the phone. The place stays. */
    fun deleteAudio() {}

    /** Cancel during a download ([Downloads.cancel]): the parts already downloaded and checked stay, and so does playback. */
    fun cancelDownload() = pauseDownload()
}

/**
 * Downloading one recording's audio files (name, URL, and size and SHA-1 where known): in the app
 * [io.github.andrepaim.libretto.download.AudioDownloads], in tests
 * [io.github.andrepaim.libretto.fake.SimulatedDownloads].
 */
interface Downloads {
    val state: StateFlow<DownloadState>

    /**
     * What is on the phone, in listening order: the SHA-1 and size of each downloaded file as its
     * bytes were written (`Checksums.Sink`), or null where there is none yet. A file is linked when
     * this equals the pack's ([InstalledBook.linked]).
     */
    val onPhone: StateFlow<List<LocalFile?>>

    /** Each part, in listening order: how much of it is on the phone, whether it is checked, what went wrong. */
    val parts: StateFlow<List<PartDownload>> get() = NO_PARTS

    fun start(files: List<AudioFile>)

    fun pause() {}

    fun answerMobileData(allow: Boolean) {}

    /** Deletes the book's audio and everything remembered of it; the mobile-data answer stays. */
    suspend fun deleteAudio() {}

    /**
     * Cancel during a download: stops it and deletes the part under way; the parts already
     * downloaded and checked stay (the reading of 2 December 2026). The next start fetches the rest.
     */
    suspend fun cancel() = pause()

    /** Where the finished file of part [index] is on the phone (whatever its checksum), or null. */
    fun pathOf(index: Int): String? = null
}

sealed interface DownloadState {
    /** At launch, until the files on the phone have been looked at once: nothing is known yet. */
    data object Checking : DownloadState

    data object NotDownloaded : DownloadState

    /**
     * [filesDone] files are downloaded and checked; the next one is under way. Bytes count the
     * whole recording.
     */
    data class Downloading(val filesDone: Int, val fileCount: Int, val bytesDone: Long, val bytesTotal: Long) : DownloadState

    /** Started, and waiting: for Wi-Fi, for a network, or for Android to run it. Nothing is fetched meanwhile. */
    data class Waiting(val reason: WaitReason, val filesDone: Int, val fileCount: Int, val bytesDone: Long, val bytesTotal: Long) : DownloadState

    /** On mobile data, and the book was never asked about: the question of confirm 13, asked once per book. */
    data class AskMobileData(val bytesLeft: Long, val filesDone: Int, val fileCount: Int) : DownloadState

    /** Every file is on the phone and matches the pack. */
    data object Downloaded : DownloadState

    /**
     * Stopped part-way (P23): some bytes or parts are on the phone, the rest is not. [problem] is
     * what stopped it, or null when it was paused. The checked parts play with read-along.
     */
    data class Partly(val filesDone: Int, val fileCount: Int, val bytesDone: Long, val bytesTotal: Long, val problem: DownloadProblem?) : DownloadState

    /** Nothing is on the phone, and [problem] says why. */
    data class Failed(val problem: DownloadProblem) : DownloadState {
        /** For logs and tests; the screens word [problem] from the app's strings. */
        val reason: String get() = problem.toString()
    }
}

enum class WaitReason {
    /** Mobile data was declined for this book, or not yet allowed for a download in the background. */
    WIFI,

    /** No network, or Android blocks this app's. */
    NETWORK,

    /** Handed to Android, which has not started it yet. */
    STARTING,
}

/** One part (audio file) of the recording, as the phone has it. */
data class PartDownload(
    val index: Int,
    val sizeBytes: Long,
    val bytesOnPhone: Long,
    val status: PartStatus,
    val problem: DownloadProblem? = null,
)

enum class PartStatus {
    NOT_DOWNLOADED,

    /** Part of the file is on the phone, from a download that stopped; the next one continues it. */
    PARTLY,
    DOWNLOADING,

    /** On the phone and its checksum is the pack's: identity established, a linked file. */
    VERIFIED,

    /** Was verified, and its bytes on the phone have changed since. Plays as audio only (P23); a download replaces it. */
    CHANGED,

    /** The archive's file is not the one the read-along was prepared for. Nothing of it was kept. */
    NOT_THE_AUDIO,

    /** The last download of it failed for another reason, given in [PartDownload.problem]. */
    FAILED,
}

/**
 * What went wrong with the download, as data: the screens word it. [retryable] says whether trying
 * again can help; [parts] are the parts it concerns, counted from 0 (empty: the whole book).
 */
sealed interface DownloadProblem {
    val retryable: Boolean
    val parts: List<Int>

    /** The build has no book, so there is nothing to download. */
    data object NoBook : DownloadProblem {
        override val retryable get() = false
        override val parts get() = emptyList<Int>()
    }

    /** The build has no usable `recording.json`, so the parts' addresses are not known. [detail]: the parser's words. */
    data class NoList(val detail: String?) : DownloadProblem {
        override val retryable get() = false
        override val parts get() = emptyList<Int>()
    }

    /** The prepared edition is not for the recording listed ([reasons]); it was refused before any request. */
    data class NotForThisRecording(
        val reasons: List<PackFit.Reason>,
        val packRecording: String,
        val listRecording: String,
        val packParts: Int,
        val listParts: Int,
    ) : DownloadProblem {
        override val retryable get() = false
        override val parts get() = emptyList<Int>()
    }

    /** The archive's bytes are not those the read-along was made from: the file changed there. Not kept. */
    data class NotTheAudio(override val parts: List<Int>, val how: Mismatch) : DownloadProblem {
        override val retryable get() = false
    }

    /** The connection failed or broke; what arrived is kept and the next try continues. */
    data class Connection(override val parts: List<Int>) : DownloadProblem {
        override val retryable get() = true
    }

    /** The archive answered [code]: 404 or 410 means the file is gone ([gone]), which trying again will not change. */
    data class ArchiveAnswered(override val parts: List<Int>, val code: Int) : DownloadProblem {
        val gone: Boolean get() = code == 404 || code == 410
        override val retryable get() = !gone
    }

    /** The archive is busy and asked to wait [retryAfterMs], or kept answering 429 or 5xx. */
    data class ArchiveBusy(override val parts: List<Int>, val retryAfterMs: Long?) : DownloadProblem {
        override val retryable get() = true
    }

    /** The phone is full: about [neededBytes] more are needed. */
    data class NoSpace(override val parts: List<Int>, val neededBytes: Long) : DownloadProblem {
        override val retryable get() = true
    }

    /** The audio could not be written ([detail]); trying again is unlikely to help. */
    data class CannotSave(override val parts: List<Int>, val detail: String?) : DownloadProblem {
        override val retryable get() = false
    }

    /** These parts were checked once and their bytes on the phone have changed since; downloading again replaces them. */
    data class ChangedOnPhone(override val parts: List<Int>) : DownloadProblem {
        override val retryable get() = true
    }

    enum class Mismatch { SIZE, CHECKSUM, NOT_IN_PACK }
}

/**
 * Playback of the book's audio files as one playlist. The members below [setSpeed] came with the
 * real player (playback/ServicePlayer); the screens use this interface and nothing of Media3.
 */
interface Player {
    val state: StateFlow<PlayerState>

    /** Makes [files] the playlist, positioned at [start] (its file and millisecond; or the first file at 0), paused. */
    fun load(files: List<AudioFile>, start: AudioPlace?)

    /**
     * Play, Resume and "Continue listening": through core's `PositionRules.play` (P17, P18, P20,
     * P21, P24, P25), from where the player is when the rules agree with the stored place.
     */
    fun play()
    fun pause()

    /** By an amount, across file boundaries, stopping at the start and the end of the recording: −15 s and +30 s on the transport row. */
    fun seekBy(deltaMs: Long)
    fun seekTo(fileIndex: Int, positionMs: Long)
    fun skipToFile(fileIndex: Int)

    /** An explicit destination takes priority over the normal Resume decision. */
    fun jumpTo(fileIndex: Int, ms: Long, play: Boolean) {
        if (!play) pause()
        seekTo(fileIndex, ms)
        if (play) play()
    }
    fun setSpeed(speed: Float)

    /** Why nothing plays when something should: a part not on the phone, one that cannot be decoded, the end of the book. */
    val issue: StateFlow<PlaybackIssue?> get() = NO_ISSUE

    /** The checked skip last jumped over (P20), for "Skipped the LibriVox notice (0:18) · Play it". */
    val skipped: StateFlow<SkippedNotice?> get() = NO_SKIP

    /** The setting "Skip checked LibriVox notices": on by default, stored. */
    val skipNotices: StateFlow<Boolean> get() = SKIPS_ON

    val sleep: StateFlow<SleepStatus?> get() = NO_SLEEP

    /** What the position rules said at the last Play or Resume or when a part was linked, until dismissed or replaced. */
    val notice: StateFlow<Notice?> get() = NO_NOTICE

    fun setSkipNotices(on: Boolean) {}

    /** "Play it" (P20): plays the skip last jumped over; it is not applied again until another file has played. */
    fun playSkipped() {}

    /** P18: "Play the last part read aloud". */
    fun playLastReadAloud() {}

    fun dismissNotice() {}

    /**
     * The caller has decided a move with the position rules and stores the Position they returned
     * (a tap on a sentence, "Mark my place here", Undo): the save point of the seek it is about to
     * ask for, at [place], stores nothing over that Position. Call it just before the seek.
     */
    fun willMoveTo(place: AudioPlace) {}

    fun sleepAfter(minutes: Int) {}
    fun sleepAtEndOfChapter() {}
    fun extendSleep() {}
    fun cancelSleep() {}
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
    /**
     * When [positionMs] was true, on `SystemClock.elapsedRealtime` (0: not known). While playing,
     * the position now is about `positionMs + (now - positionAtMs) * speed`, so a late report
     * need not delay the highlight.
     */
    val positionAtMs: Long = 0,
    /**
     * How each part is played now, in playlist order (playback/StreamRule): from its file on the
     * phone, streamed, or waiting for its download, a network or Wi-Fi. Empty until the player has
     * the recording.
     */
    val parts: List<PartPlay> = emptyList(),
    /** Playback was asked for and the player is waiting for audio: a stream filling its buffer, or a seek in one. */
    val buffering: Boolean = false,
) {
    /** How the current part is played now; null before the player has the recording. */
    val part: PartPlay? get() = parts.getOrNull(fileIndex)

    /** The current part comes by streaming: the player's "Streaming". */
    val streaming: Boolean get() = part == PartPlay.STREAMED

    val fileDurationMs: Long get() = fileDurationsMs.getOrElse(fileIndex) { 0 }
    val bookPositionMs: Long get() = fileDurationsMs.take(fileIndex).sum() + positionMs
    val bookDurationMs: Long get() = fileDurationsMs.sum()
}

/**
 * The stored place of one recording: core's [Position] (docs/position-rules.md, "What is stored"),
 * moved only by core's `PositionRules`. In the app each recording has its own
 * (`library/FilePositionStores`), and `AppContainer.positions` is the open recording's.
 */
interface PositionStore {
    /** The stored Position, or null when there is none (or until [loaded]). */
    val position: StateFlow<Position?>

    /** True once the stored Position has been read, or found missing or refused. */
    val loaded: StateFlow<Boolean>

    /** Keeps [position] at once and stores it; never on the caller's thread. */
    suspend fun save(position: Position)

    /** A stored place that could not be read or written, for Home to say once; null otherwise. */
    val trouble: StateFlow<PlaceTrouble?> get() = NO_TROUBLE

    /** Home has said it. */
    fun dismissTrouble() {}
}

enum class PlaceTrouble {
    /** The stored place was damaged or of another version, and was set aside: the app starts with no place. */
    REFUSED,

    /** The stored place could not be read from the phone's storage. */
    UNREADABLE,

    /** The place could not be written; it is kept until the app closes. */
    NOT_SAVED,
}

/**
 * The save points of position-rules.md P4: pause, seek, a change of file, every 10 seconds of
 * playback, going to the background. The player emits every one of them, whoever caused it; this
 * asks it for one now (the activity, when the app goes to the background).
 */
interface SavePoints {
    fun save(reason: SaveReason)
}

private val NO_PARTS: StateFlow<List<PartDownload>> = MutableStateFlow<List<PartDownload>>(emptyList()).asStateFlow()
private val NO_STREAMING: StateFlow<Set<Int>> = MutableStateFlow<Set<Int>>(emptySet()).asStateFlow()
private val NO_ISSUE: StateFlow<PlaybackIssue?> = MutableStateFlow<PlaybackIssue?>(null).asStateFlow()
private val NO_SKIP: StateFlow<SkippedNotice?> = MutableStateFlow<SkippedNotice?>(null).asStateFlow()
private val SKIPS_ON: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
private val NO_SLEEP: StateFlow<SleepStatus?> = MutableStateFlow<SleepStatus?>(null).asStateFlow()
private val NO_NOTICE: StateFlow<Notice?> = MutableStateFlow<Notice?>(null).asStateFlow()
private val NO_TROUBLE: StateFlow<PlaceTrouble?> = MutableStateFlow<PlaceTrouble?>(null).asStateFlow()
