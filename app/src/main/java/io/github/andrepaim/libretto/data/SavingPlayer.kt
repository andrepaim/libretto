package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.playback.AudiobookPlayer
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.SavePoint
import io.github.andrepaim.libretto.playback.SkippedNotice
import io.github.andrepaim.libretto.playback.SleepStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import libretto.core.AudioPlace
import libretto.core.Notice
import libretto.core.PlayCommand
import libretto.core.Playback
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.SaveReason
import libretto.core.Skip
import io.github.andrepaim.libretto.playback.SaveReason as PlayerSaveReason

/**
 * The player the screens use, and the one path by which the place is saved.
 *
 * Saving (position-rules.md P4, P16): every save point comes from [inner]'s `saves`, whoever
 * caused it (the app's commands, the lock screen, a headset, the player going on to the next part,
 * a checked skip, every 10 s of playing, the app going to the background, the service stopping).
 * Each one goes once through [PositionRules.listen] and into [positions]. The skip has already been
 * applied by playback's NoticeSkipper, so `listen` is asked at the place the player is, with skips
 * off: the stored place is where the player is, and its text place is text(a). A save that would
 * change neither place is not written; a passive one (background, service stopped) while paused at
 * the place already saved is dropped, so a place set meanwhile by the reader is not put back.
 *
 * Play and Resume go through [PositionRules.play] (P3, P17, P18, P21, P24, P25): when the rules
 * keep the stored audio place, playback goes on from where the player is; when they move it, the
 * player is moved there first and the new Position is stored. At the end of the book, which the
 * rules do not cover, Play starts the book again from its beginning.
 *
 * Everything here runs on the main thread ([scope] is the process's, `Dispatchers.Main.immediate`
 * in the app): the collector of save points and the screens' calls never run at the same time, and
 * a Position is read, decided and handed to [positions] without suspending in between.
 */
class SavingPlayer(
    private val inner: AudiobookPlayer,
    private val positions: PositionStore,
    private val books: BookRepository,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val clock: () -> Long = System::currentTimeMillis,
) : Player, SavePoints {
    override val state: StateFlow<PlayerState> get() = inner.state
    override val issue: StateFlow<PlaybackIssue?> get() = inner.issue
    override val skipped: StateFlow<SkippedNotice?> get() = inner.skipped
    override val sleep: StateFlow<SleepStatus?> get() = inner.sleep
    override val skipNotices: StateFlow<Boolean> get() = settings.skipNotices

    private val _notice = MutableStateFlow<Notice?>(null)
    override val notice: StateFlow<Notice?> = _notice.asStateFlow()

    /** The audio place this object last stored from a save point of the player; main thread only. */
    private var lastFromPlayer: AudioPlace? = null

    /** A move decided by the rules elsewhere ([willMoveTo]): its save point is not stored over the rule's Position. */
    private var ruled: AudioPlace? = null

    init {
        scope.launch { inner.saves.collect { keep(it) } }
        scope.launch { settings.skipNotices.collect { inner.setSkipNotices(it) } }
    }

    // ---------------------------------------------------------------- saving

    private val _pausesKept = MutableStateFlow(0)

    /**
     * How many of this book's pause save points have been dealt with: when it goes up, the place
     * the player stopped at is in [positions] (stored, or found already there). The companion waits
     * for it after its pause, so that its limit is where the book stopped (#160).
     */
    val pausesKept: StateFlow<Int> = _pausesKept.asStateFlow()

    private fun keep(point: SavePoint) {
        keepPoint(point)
        if (point.reason == PlayerSaveReason.PAUSE && point.place.recording == books.rulesBook.value?.recording) _pausesKept.value += 1
    }

    private fun keepPoint(point: SavePoint) {
        val book = books.rulesBook.value ?: return
        if (point.place.recording != book.recording) return // not this book's (a test's tones, an old recording)
        val decided = ruled
        if (decided != null) {
            if (sameSpot(point.place, decided)) {
                lastFromPlayer = decided
                return
            }
            ruled = null
        }
        val passive = point.reason == PlayerSaveReason.BACKGROUND || point.reason == PlayerSaveReason.SERVICE_STOPPED
        if (passive && !point.isPlaying && lastFromPlayer?.let { sameSpot(point.place, it) } == true) return
        val now = positions.position.value ?: Position()
        val event = when (point.reason) {
            PlayerSaveReason.PAUSE -> PositionRules.ListenEvent.PAUSE
            PlayerSaveReason.SEEK -> PositionRules.ListenEvent.SEEK
            else -> PositionRules.ListenEvent.PROGRESS
        }
        val next = PositionRules.listen(
            now, book, point.place.file, point.place.ms, clock(), Playback(point.isPlaying, skipsOn = false), event,
        ).position
        lastFromPlayer = next.audio
        if (next.audio == now.audio && next.text == now.text && next.recording == now.recording) return
        store(next)
    }

    private fun sameSpot(a: AudioPlace, b: AudioPlace) = a.recording == b.recording && a.file == b.file && a.ms == b.ms

    override fun willMoveTo(place: AudioPlace) {
        ruled = place
    }

    /**
     * Hands [p] to the store; on the main thread the store has it before this returns. With the
     * open recording's place ([OpenPlace]), [p] goes to the store of the recording open now, even
     * if another is opened before the save runs.
     */
    private fun store(p: Position) {
        val open = positions as? OpenPlace
        val target = open?.store
        if (open == null || target == null) {
            scope.launch { positions.save(p) }
            return
        }
        open.show(p, target)
        scope.launch { target.save(p) }
    }

    /**
     * P32 on the open recording, including jumps to a chapter within an audio file.
     */
    override fun jumpTo(fileIndex: Int, ms: Long, play: Boolean) {
        val book = books.rulesBook.value ?: return
        if (fileIndex !in book.files.indices || ms < 0) return
        val out = PositionRules.chooseSection(positions.position.value ?: Position(), book, fileIndex, clock(), ms)
        val target = out.position.audio ?: return
        if (!play) inner.pause()
        _notice.value = null
        announced = null
        // A deliberate seek must not resume from the previous text position, even at the end of a book.
        ruled = target
        store(out.position)
        inner.seekTo(target.file, target.ms)
        if (play) inner.play()
    }

    /**
     * Another recording is about to be opened (the library asks): the place of the one open now is
     * taken from where the player is and stored, as at a pause, and the player pauses. A save point
     * of this recording that arrives after the switch is not stored over another recording's place
     * ([keep] drops it). Nothing is stored when nothing was played or moved since it was loaded (P3),
     * nor when the player is still where its last save point put it: a place the reader set since
     * (P13) is not put back, as [keep] does for a passive save.
     */
    fun beforeSwitch() {
        val book = books.rulesBook.value
        val s = inner.state.value
        val stored = positions.position.value ?: Position()
        val last = lastFromPlayer
        val moved = last == null || last.recording != book?.recording || last.file != s.fileIndex || last.ms != s.positionMs
        if (book != null && s.loaded && last != null && moved) {
            val next = PositionRules.listen(
                stored, book, s.fileIndex, s.positionMs, clock(), Playback(false, skipsOn = false), PositionRules.ListenEvent.PAUSE,
            ).position
            if (next.audio != stored.audio || next.text != stored.text) store(next)
        }
        inner.pause()
        lastFromPlayer = null
        ruled = null
        announced = null
        _notice.value = null
    }

    override fun save(reason: SaveReason) {
        inner.saveNow(
            when (reason) {
                SaveReason.PAUSE -> PlayerSaveReason.PAUSE
                SaveReason.SEEK, SaveReason.EXPLICIT -> PlayerSaveReason.SEEK
                SaveReason.FILE_CHANGED -> PlayerSaveReason.FILE_CHANGE
                SaveReason.ELAPSED -> PlayerSaveReason.PERIODIC
                SaveReason.BACKGROUND -> PlayerSaveReason.BACKGROUND
            },
        )
    }

    // ---------------------------------------------------------------- Play and Resume

    override fun play() {
        when (val d = decidePlay()) {
            PlayDecision.AtEnd -> {
                // The rules say nothing about a finished book; Media3 would restart the last part.
                inner.skipToFile(0)
                inner.play()
            }
            PlayDecision.Not -> Unit
            PlayDecision.Here -> inner.play()
            is PlayDecision.From -> {
                inner.seekTo(d.at.file, d.at.ms)
                inner.play()
            }
        }
    }

    /**
     * A Play from outside the app (the notification, the lock screen, a headset, Bluetooth) on a
     * player that has the recording: decided by the same rules as [play] (P17, P18, P24, P25), with
     * the Position they decide stored and their notice shown; the player is not touched. The media
     * session then plays [PlayDecision.Here], moves to [PlayDecision.From]'s place first, or plays
     * nothing ([PlayDecision.Not], P18). At the end of the book it is [PlayDecision.Here]: the
     * player itself starts the book again. Main thread.
     */
    fun outsidePlay(): PlayDecision = decidePlay().let { if (it == PlayDecision.AtEnd) PlayDecision.Here else it }

    /** What Play does now, by the rules; stores what they decide and shows their notice. */
    private fun decidePlay(): PlayDecision {
        val book = books.rulesBook.value
        val s = inner.state.value
        if (book == null || !s.loaded) return PlayDecision.Here
        if (atEnd(s)) {
            _notice.value = null
            announced = null
            return PlayDecision.AtEnd
        }
        // A move the caller has just decided with the rules (a tap on a sentence, Undo): play from there.
        if (ruled != null) {
            _notice.value = null
            announced = null
            return PlayDecision.Here
        }
        val stored = positions.position.value ?: Position()
        // P20 is applied by the player when it starts inside a checked skip, so not here.
        val out = PositionRules.play(stored, book, clock(), Playback(playing = false, skipsOn = false))
        // What the opening of the recording said (a switch's P23, P27) stays when Play has nothing to say.
        _notice.value = out.notice ?: announced
        announced = null
        val target = (out.play as? PlayCommand.PlayFrom)?.place
        if (target == null) {
            // P18: nothing is read aloud after the place; nothing plays and no place changes.
            if (out.notice is Notice.RecordingEndsBefore) return PlayDecision.Not
            // P3 without timings for the text place: this build has no section chooser; play where the player is.
            return PlayDecision.Here
        }
        val decided = stored.audio != null && out.position != stored
        if (decided) store(out.position) // P17, P24, P25
        // The rules kept the place the player itself saved: the player is there, or ahead by what is not saved yet.
        val keep = target == stored.audio && stored.audio == lastFromPlayer
        if (keep || (s.fileIndex == target.file && s.positionMs == target.ms)) return PlayDecision.Here
        if (decided) ruled = target
        return PlayDecision.From(io.github.andrepaim.libretto.playback.FilePoint(target.file, target.ms))
    }

    /**
     * A Play from outside the app with nothing in the player (a headset's or Bluetooth play after
     * the process died, PlaybackService.onPlaybackResumption): where it starts, decided by the same
     * rules as [play] (P17, P18, P24, P25), with the Position they decide stored and their notice
     * shown. The player is not touched: the media session loads it at the place returned. Null when
     * nothing is to play (P18: nothing read aloud after the text place).
     */
    fun resumePlace(): io.github.andrepaim.libretto.playback.FilePoint? {
        val book = books.rulesBook.value
        val s = inner.state.value
        val here = io.github.andrepaim.libretto.playback.FilePoint(s.fileIndex, s.positionMs)
        if (book == null || !s.loaded) return here
        if (atEnd(s)) return io.github.andrepaim.libretto.playback.FilePoint(0, 0)
        val stored = positions.position.value ?: Position()
        val out = PositionRules.play(stored, book, clock(), Playback(playing = false, skipsOn = false))
        _notice.value = out.notice
        announced = null
        val target = (out.play as? PlayCommand.PlayFrom)?.place
            ?: return if (out.notice is Notice.RecordingEndsBefore) null else here
        val decided = stored.audio != null && out.position != stored
        if (decided) {
            store(out.position)
            ruled = target
        }
        return io.github.andrepaim.libretto.playback.FilePoint(target.file, target.ms)
    }

    private fun atEnd(s: PlayerState): Boolean {
        if (inner.issue.value == PlaybackIssue.RecordingEnded) return true
        val last = s.fileDurationsMs.lastIndex
        // A length of 0 is not known (the catalog's, for a section LibriVox gives no playtime): only the player's end says so then.
        return last >= 0 && s.fileIndex == last && s.fileDurationMs > 0 && s.positionMs >= s.fileDurationMs - END_SLACK_MS
    }

    /** P18: "Play the last part read aloud", as P10 on the last timed sentence before the text place. */
    override fun playLastReadAloud() {
        val book = books.rulesBook.value ?: return
        val stored = positions.position.value ?: return
        val out = PositionRules.playLastReadAloud(stored, book, clock(), inner.state.value.isPlaying)
        val target = (out.play as? PlayCommand.PlayFrom)?.place ?: return
        _notice.value = null
        store(out.position)
        ruled = target
        inner.seekTo(target.file, target.ms)
        inner.play()
    }

    /** P20 "Play it": the rules' place is stored (the skip's start), and the player plays the skip. */
    override fun playSkipped() {
        val notice = inner.skipped.value
        val book = books.rulesBook.value
        if (notice != null && book != null) {
            val skip = book.map?.skipsOf(notice.file)?.firstOrNull { it.startMs == notice.startMs }
                ?: Skip(notice.startMs, notice.endMs, notice.kind ?: "notice")
            val out = PositionRules.playSkip(positions.position.value ?: Position(), book, notice.file, skip, clock())
            store(out.position)
            out.position.audio?.let { ruled = it }
        }
        inner.playSkipped()
    }

    /**
     * A notice decided by the rules outside the player, as a recording is opened (P27, the edition
     * updated; a switch's P21, P23 and P17), for the screens to show until dismissed or replaced.
     * The first Play after it keeps it unless the rules then say something else.
     */
    fun announce(notice: Notice) {
        announced = notice
        _notice.value = notice
    }

    /** The notice of [announce], until Play or a dismissal. */
    private var announced: Notice? = null

    override fun dismissNotice() {
        announced = null
        _notice.value = null
    }

    /**
     * Parts that have just been downloaded and checked (P22, P28): the rules decide what the stored
     * place becomes now that they are linked; the player has already been given the files.
     */
    fun partsLinked(files: Set<Int>, book: RulesBook) {
        for (file in files.sorted()) {
            val stored = positions.position.value ?: return
            val out = PositionRules.downloadChecked(stored, book, file, clock(), inner.state.value.isPlaying)
            if (out.position != stored) store(out.position)
            if (out.notice != null) _notice.value = out.notice
            // P24 when the place was set in other bytes: the player goes where the rules say (playing
            // on, or paused there), and its save point there is not stored over the rules' Position.
            // ToDownloadedFile (P22) is the player's own: it moves to the file at the same millisecond.
            val target = when (val play = out.play) {
                is PlayCommand.PlayFrom -> play.place
                is PlayCommand.Load -> play.place
                else -> null
            }
            if (target != null) {
                ruled = target
                inner.seekTo(target.file, target.ms)
            }
        }
    }

    // ---------------------------------------------------------------- the rest, as the player has it

    override fun load(files: List<AudioFile>, start: AudioPlace?) = inner.load(files, start)
    override fun pause() = inner.pause()
    override fun seekBy(deltaMs: Long) = inner.seekBy(deltaMs)
    override fun seekTo(fileIndex: Int, positionMs: Long) = inner.seekTo(fileIndex, positionMs)
    override fun skipToFile(fileIndex: Int) = inner.skipToFile(fileIndex)
    override fun setSpeed(speed: Float) = inner.setSpeed(speed)
    override fun setSkipNotices(on: Boolean) = settings.setSkipNotices(on)
    override fun sleepAfter(minutes: Int) = inner.sleepAfter(minutes)
    override fun sleepAtEndOfChapter() = inner.sleepAtEndOfChapter()
    override fun extendSleep() = inner.extendSleep()
    override fun cancelSleep() = inner.cancelSleep()

    private companion object {
        /** As the player's: how close to the last file's end counts as the end of the book. */
        const val END_SLACK_MS = 1_000L
    }
}

/** What a Play does, by the position rules ([SavingPlayer.outsidePlay]). */
sealed interface PlayDecision {
    /** Play from where the player is. */
    data object Here : PlayDecision

    /** Move to [at] first, then play. */
    data class From(val at: io.github.andrepaim.libretto.playback.FilePoint) : PlayDecision

    /** Play nothing (P18: nothing is read aloud after the place). */
    data object Not : PlayDecision

    /** At the end of the book: it starts again from its beginning. */
    data object AtEnd : PlayDecision
}
