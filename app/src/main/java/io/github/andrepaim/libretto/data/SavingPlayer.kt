package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import libretto.core.AudioPlace
import libretto.core.Playback
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.SaveReason

/**
 * The player the screens use: [inner] (the fake now, Media3 later) with the save points of
 * position-rules.md P4 around it. Each save asks core's [PositionRules.listen] for the new
 * Position at the player's file and millisecond, and stores it.
 *
 * - Pause, a seek (−15 s, +30 s, the scrubber) and a part chosen ([skipToFile]) save when the
 *   screens ask for them, through this object.
 * - A change of file while playing and every 10 seconds of playback are seen in [inner]'s state:
 *   any player that keeps `state` up to date while it plays gets them (the fake never plays).
 * - Going to the background is [save] with [SaveReason.BACKGROUND], from the activity.
 *
 * Nothing is saved before something was played or moved, so opening and closing the app does not
 * invent a place (P3). The P20 skip that [PositionRules.listen] may ask for is not yet applied:
 * it needs a linked file, which needs the real download.
 */
class SavingPlayer(
    private val inner: Player,
    private val positions: PositionStore,
    private val books: BookRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : Player, SavePoints {
    override val state: StateFlow<PlayerState> get() = inner.state

    // The state last seen, the playback since the last save (media milliseconds), and whether
    // anything was played or moved since then.
    private var seen: PlayerState = inner.state.value
    private var playedMs = 0L
    private var dirty = false

    init {
        scope.launch { inner.state.collect { observe(it) } }
    }

    private fun observe(now: PlayerState) {
        val before = seen
        seen = now
        if (!now.loaded || !before.loaded) return
        if (now.isPlaying) dirty = true
        if (!(now.isPlaying && before.isPlaying)) return
        if (now.fileIndex != before.fileIndex) {
            save(SaveReason.FILE_CHANGED) // the player went on to the next part
        } else if (now.positionMs > before.positionMs) {
            playedMs += now.positionMs - before.positionMs
            if (PositionRules.autosaveDue(0, playedMs)) save(SaveReason.ELAPSED)
        }
    }

    /** Runs a command of the screens on [inner], and takes its result as seen, so it is not taken for playback. */
    private inline fun command(block: () -> Unit) {
        block()
        seen = inner.state.value
    }

    override fun load(files: List<AudioFile>, start: AudioPlace?) = command { inner.load(files, start) }
    override fun play() = command { inner.play(); dirty = true }
    override fun setSpeed(speed: Float) = command { inner.setSpeed(speed) }

    override fun pause() {
        val wasPlaying = inner.state.value.isPlaying
        command { inner.pause() }
        if (wasPlaying) save(SaveReason.PAUSE)
    }

    override fun seekBy(deltaMs: Long) {
        command { inner.seekBy(deltaMs) }
        save(SaveReason.SEEK, explicit = true)
    }

    override fun seekTo(fileIndex: Int, positionMs: Long) {
        val file = inner.state.value.fileIndex
        command { inner.seekTo(fileIndex, positionMs) }
        save(if (fileIndex != file) SaveReason.FILE_CHANGED else SaveReason.SEEK, explicit = true)
    }

    override fun skipToFile(fileIndex: Int) {
        command { inner.skipToFile(fileIndex) }
        save(SaveReason.FILE_CHANGED, explicit = true)
    }

    override fun save(reason: SaveReason) = save(reason, explicit = false)

    /** P4: the Position at the player's place, worked out by the rules, stored. [explicit]: a seek or a part chosen. */
    private fun save(reason: SaveReason, explicit: Boolean) {
        val s = inner.state.value
        if (!s.loaded) return
        if (explicit) dirty = true
        if (!dirty && !s.isPlaying) return
        val book = books.rulesBook.value ?: return
        val event = when (reason) {
            SaveReason.PAUSE -> PositionRules.ListenEvent.PAUSE
            SaveReason.SEEK -> PositionRules.ListenEvent.SEEK
            else -> PositionRules.ListenEvent.PROGRESS
        }
        val now = positions.position.value ?: Position()
        val next = PositionRules.listen(now, book, s.fileIndex, s.positionMs, clock(), Playback(s.isPlaying), event).position
        playedMs = 0
        dirty = false
        scope.launch { positions.save(next) }
    }
}
