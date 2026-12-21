package io.github.andrepaim.libretto.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.SkippedNotice
import io.github.andrepaim.libretto.playback.SleepStatus
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.bookTimeLeftMs
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import libretto.core.Notice

sealed interface PlayerUiState {
    data object Loading : PlayerUiState
    data object NoBook : PlayerUiState

    data class Ready(
        val book: BookCard,
        val readBy: String?,
        val readAlong: ReadAlong,
        /** LibriVox's section title of the current file, or "Part n". */
        val partTitle: String,
        val partNumber: Int,
        val partCount: Int,
        val positionMs: Long,
        val partDurationMs: Long,
        val bookPositionMs: Long,
        val bookDurationMs: Long,
        val isPlaying: Boolean,
        val speed: Float,
        val download: DownloadState,
        /** Why nothing plays: the part is not on the phone, cannot be decoded, the book has ended. */
        val issue: PlaybackIssue? = null,
        /** The checked skip last jumped over: "Skipped the LibriVox notice (0:18) · Play it". */
        val skipped: SkippedNotice? = null,
        /** The setting "Skip checked LibriVox notices". */
        val skipNotices: Boolean = true,
        val sleep: SleepStatus? = null,
        /** What the position rules said at the last Play (P17, P18, P22, P23, P24, P25), for the screen to word. */
        val notice: Notice? = null,
        /** The current part as the phone has it (null before the files were looked at). */
        val part: PartDownload? = null,
        /**
         * What the recording offers when it is not read-along ready (an audio-only recording);
         * null for a prepared one. Without read-along there is no Read along and no companion,
         * and the player says why.
         */
        val offers: Offers? = null,
        /** The current part is played from its address, not from the phone: "Streaming". */
        val streaming: Boolean = false,
        /** The work has other recordings: the overflow menu offers Switch recording. */
        val canSwitch: Boolean = false,
        /**
         * The current part would stream and waits for Wi-Fi: mobile data is not allowed for this
         * recording. The player offers "Use mobile data for this book" (the one answer per
         * recording that downloads ask for too, position-rules.md confirm 13).
         */
        val waitsForWifi: Boolean = false,
        /** A prepared recording's current part is streamed: read-along starts when it has downloaded (P21). */
        val readAlongWaits: Boolean = false,
        /** Every part of the recording, in listening order, for the list of parts (the Contents button). */
        val parts: List<PlayerPart> = emptyList(),
        /** The catalog still lists the recording (the screen sets it from the shelf): its parts can be downloaded. */
        val listed: Boolean = true,
        val chapters: List<AudioChapter> = AudioChapters.build(parts, emptyList(), emptySet()),
        val bookTimeLeftMs: Long? = null,
    ) : PlayerUiState {
        val chapterIndex: Int get() = AudioChapters.current(chapters, partNumber - 1, positionMs)
        val chapter: AudioChapter? get() = chapters.getOrNull(chapterIndex)
        val knownDuration: Boolean get() = bookDurationMs > 0 && parts.all { it.durationMs > 0 }

        /** Read along and the companion are offered: the build's book, or a recording with read-along. */
        val readsAlong: Boolean get() = offers?.readAlong ?: true
        /** P23: the current part is on the phone with other bytes than the pack's; it plays as audio only. */
        val audioOnly: Boolean get() = part?.status == PartStatus.CHANGED

        /** The current part's file is on the phone (checked, or changed since): "On this phone". */
        val partOnPhone: Boolean get() = download == DownloadState.Downloaded || part?.status == PartStatus.VERIFIED || part?.status == PartStatus.CHANGED

        /**
         * "LibriVox notices skipped": the setting is on and this part's notices are checked, which
         * needs a prepared edition's timings; a recording without them skips nothing.
         */
        val noticesSkipped: Boolean get() = skipNotices && readAlong == ReadAlong.READY && readsAlong && !audioOnly && !streaming && parts.getOrNull(partNumber - 1)?.readAlong != false

        /** The download is under way or waiting: a missing part will come by itself. */
        val downloading: Boolean get() = download is DownloadState.Downloading || download is DownloadState.Waiting

        /** The part is not on the phone, or could not stream: "Download", when the recording can still be downloaded. */
        private val partMissing: Boolean get() = issue is PlaybackIssue.FileMissing || issue is PlaybackIssue.StreamFailed
        val offersDownload: Boolean get() = partMissing && !downloading && listed

        /** In place of Download: the catalog no longer lists the recording; what is on the phone still plays. */
        val saysNotInCatalog: Boolean get() = partMissing && !downloading && !listed
    }
}

/**
 * Each part's length as the screens show it (#167): the catalog's, or, for a part it gives none
 * (0), the one the player has learned (PlayerState.fileDurationsMs); 0 while neither is known.
 */
internal fun partLengths(files: List<io.github.andrepaim.libretto.data.AudioFile>, player: io.github.andrepaim.libretto.data.PlayerState): List<Long> =
    files.mapIndexed { i, f -> f.durationMs.takeIf { it > 0 } ?: player.fileDurationsMs.getOrNull(i)?.takeIf { it > 0 } ?: 0 }

class PlayerViewModel(private val books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    // The combine below also runs for ordinary position ticks. Build the list only when its inputs change.
    private var lastBook: BookState.Ready? = null
    private var lastParts: List<PlayerPart> = emptyList()
    private var lastLinked: Set<Int> = emptySet()
    private var starts: List<ChapterStart> = emptyList()
    private var entries: List<AudioChapter> = emptyList()

    private fun chapters(book: BookState.Ready, parts: List<PlayerPart>, linked: Set<Int>): List<AudioChapter> {
        if (book !== lastBook || parts != lastParts || linked != lastLinked) {
            if (book !== lastBook) starts = AudioChapters.starts(book.installed)
            lastBook = book
            lastParts = parts
            lastLinked = linked
            entries = AudioChapters.build(parts, starts, linked)
        }
        return entries
    }

    private val extras = combine(player.issue, player.skipped, player.skipNotices, player.sleep, player.notice) { issue, skipped, skips, sleep, notice ->
        Extras(issue, skipped, skips, sleep, notice)
    }

    private data class Extras(val issue: PlaybackIssue?, val skipped: SkippedNotice?, val skipNotices: Boolean, val sleep: SleepStatus?, val notice: Notice?)

    val state: StateFlow<PlayerUiState> = combine(snapshots(books, player, positions), extras, books.parts, books.streaming) { s, x, parts, streams ->
        when (val b = s.book) {
            BookState.Loading -> PlayerUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> PlayerUiState.NoBook
            // A recording with no parts (a damaged shelf) has nothing to play.
            is BookState.Ready -> if (b.book.files.isEmpty()) PlayerUiState.NoBook else {
                val p = s.player
                val index = p.fileIndex.coerceIn(0, b.book.files.lastIndex)
                val lengths = partLengths(b.book.files, p)
                val playerParts = b.book.files.mapIndexed { i, f ->
                    // P21, P23: a streamed part, or one whose bytes changed, plays as audio only;
                    // a part the timing map does not time never reads along. One not on the phone yet will.
                    val play = p.parts.getOrNull(i)
                    val timed = s.rulesBook?.map?.hasTiming(i) != false
                    val readAlong = b.book.readAlong != ReadAlong.AUDIO_ONLY && timed && parts.getOrNull(i)?.status != PartStatus.CHANGED && play != PartPlay.STREAMED
                    PlayerPart(f.title, lengths[i], play, readAlong)
                }
                val linked = playerParts.indices.filterTo(mutableSetOf()) { i ->
                    playerParts[i].readAlong && i !in streams && s.rulesBook?.linked(i) == true
                }
                PlayerUiState.Ready(
                    book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong != ReadAlong.AUDIO_ONLY),
                    readBy = Format.readBy(b.book.readers),
                    readAlong = b.book.readAlong,
                    partTitle = b.book.files[index].title ?: "Part ${index + 1}",
                    partNumber = index + 1,
                    partCount = b.book.files.size,
                    positionMs = p.positionMs,
                    partDurationMs = lengths[index],
                    bookPositionMs = lengths.take(index).sum() + p.positionMs,
                    bookDurationMs = lengths.sum(),
                    bookTimeLeftMs = bookTimeLeftMs(lengths, index, p.positionMs, p.speed),
                    isPlaying = p.isPlaying,
                    speed = p.speed,
                    download = s.download,
                    issue = x.issue,
                    skipped = x.skipped,
                    skipNotices = x.skipNotices,
                    sleep = x.sleep,
                    notice = x.notice,
                    part = parts.getOrNull(index),
                    offers = Offers.AUDIO_ONLY.takeIf { b.book.readAlong == ReadAlong.AUDIO_ONLY },
                    streaming = index in streams,
                    waitsForWifi = p.parts.getOrNull(index) == PartPlay.WAITS_FOR_WIFI ||
                        (x.issue as? PlaybackIssue.StreamWaits)?.let { it.wifi && it.file == index } == true,
                    readAlongWaits = b.book.readAlong != ReadAlong.AUDIO_ONLY && (index in streams || p.parts.getOrNull(index) == PartPlay.STREAMED),
                    parts = playerParts,
                    chapters = chapters(b, playerParts, linked),
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlayerUiState.Loading)

    /** Play goes through the rules (the screens' player); pause is a save point. */
    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
    fun back15() = player.seekBy(-15_000)
    fun forward30() = player.seekBy(30_000)

    /** The scrubber, released at [fraction] of the current part. */
    fun seekToFraction(fraction: Float) {
        val p = player.state.value
        player.seekTo(p.fileIndex, (p.fileDurationMs * fraction.coerceIn(0f, 1f)).toLong())
    }

    /**
     * A part chosen in the list of parts: the player goes to its start, playing or paused as it
     * was. The part already playing is left where it is.
     */
    fun choosePart(index: Int) {
        val p = player.state.value
        if (index == p.fileIndex || index !in p.fileDurationsMs.indices) return
        player.skipToFile(index)
    }

    /** Choosing another chapter in the same file also works when its start is zero. */
    private fun chooseChapter(target: AudioChapter) {
        if (target.file !in player.state.value.fileDurationsMs.indices) return
        if (target.ms == 0L) player.skipToFile(target.file) else player.seekTo(target.file, target.ms)
    }

    fun setSpeed(speed: Float) = player.setSpeed(speed)
    fun setSkipNotices(on: Boolean) = player.setSkipNotices(on)
    fun playSkipped() = player.playSkipped()
    fun playLastReadAloud() = player.playLastReadAloud()
    fun dismissNotice() = player.dismissNotice()
    fun sleepAfter(minutes: Int) = player.sleepAfter(minutes)
    fun sleepAtEndOfChapter() = player.sleepAtEndOfChapter()
    fun extendSleep() = player.extendSleep()
    fun cancelSleep() = player.cancelSleep()

    /** "Download" on a part that is not on the phone: the whole book's download, which fetches what is missing. */
    fun download() = books.startDownload()

    /** "Use mobile data for this book", where a part waits for Wi-Fi: the recording's mobile-data answer, yes. */
    fun useMobileData() = books.answerMobileData(true)

    /** What the screen's sheet, notices and issue line call. */
    val actions = PlayerActions(
        onSpeed = ::setSpeed, onSkipNotices = ::setSkipNotices, onPlaySkipped = ::playSkipped,
        onPlayLastReadAloud = ::playLastReadAloud, onDismissNotice = ::dismissNotice,
        onSleepAfter = ::sleepAfter, onSleepAtEndOfChapter = ::sleepAtEndOfChapter,
        onExtendSleep = ::extendSleep, onCancelSleep = ::cancelSleep, onDownload = ::download,
        onUseMobileData = ::useMobileData, onChoosePart = ::choosePart, onChooseChapter = ::chooseChapter,
    )
}
