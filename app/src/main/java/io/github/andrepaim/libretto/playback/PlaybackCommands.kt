package io.github.andrepaim.libretto.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands

/**
 * The app's own commands to the playback service, beyond Media3's player commands. Offered only
 * to controllers of this app; the lock screen, a car or another app never see them.
 */
internal object PlaybackCommands {
    const val FILE = "file"
    const val MS = "ms"
    const val DELTA_MS = "deltaMs"
    const val DURATION_MS = "durationMs"

    /** Make the recording in [PlaybackHub.recording] the playlist, at [FILE] and [MS], paused. */
    val LOAD = command("LOAD")
    /** Seek by [DELTA_MS] across file boundaries. */
    val SEEK_BY = command("SEEK_BY")
    /** "Play it": play the checked skip last jumped over. */
    val PLAY_SKIPPED = command("PLAY_SKIPPED")
    val SLEEP_FOR = command("SLEEP_FOR")
    val SLEEP_END_OF_CHAPTER = command("SLEEP_END_OF_CHAPTER")
    val SLEEP_EXTEND = command("SLEEP_EXTEND")
    val SLEEP_CANCEL = command("SLEEP_CANCEL")
    /** The app went to the background: a moment to save the place (P4). */
    val APP_BACKGROUND = command("APP_BACKGROUND")

    val all = listOf(LOAD, SEEK_BY, PLAY_SKIPPED, SLEEP_FOR, SLEEP_END_OF_CHAPTER, SLEEP_EXTEND, SLEEP_CANCEL, APP_BACKGROUND)

    fun sessionCommands(base: SessionCommands): SessionCommands = base.buildUpon().apply { all.forEach(::add) }.build()

    fun place(file: Int, ms: Long) = Bundle().apply { putInt(FILE, file); putLong(MS, ms) }
    fun delta(ms: Long) = Bundle().apply { putLong(DELTA_MS, ms) }
    fun duration(ms: Long) = Bundle().apply { putLong(DURATION_MS, ms) }

    private fun command(name: String) = SessionCommand("io.github.andrepaim.libretto.playback.$name", Bundle.EMPTY)
}
