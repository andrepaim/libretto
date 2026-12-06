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
    /** The recording in [PlaybackHub.recording] has changed on the phone (a part checked or deleted): keep playing. */
    val UPDATE = command("UPDATE")
    /** No recording is open: let go of the playlist and the recording, so that nothing plays it. */
    val UNLOAD = command("UNLOAD")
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

    // The app sends even play, pause and seeks as its own commands: Media3 keeps custom commands
    // in order among themselves, not with player commands, and a seek must not overtake the LOAD.
    val PLAY = command("PLAY")
    val PAUSE = command("PAUSE")
    /** A seek by the person to [FILE] at [MS]. */
    val SEEK_TO = command("SEEK_TO")
    /** A part chosen: [FILE] from its start. */
    val SKIP_TO_FILE = command("SKIP_TO_FILE")
    const val SPEED = "speed"
    val SET_SPEED = command("SET_SPEED")

    val all = listOf(
        LOAD, UPDATE, UNLOAD, SEEK_BY, PLAY_SKIPPED, SLEEP_FOR, SLEEP_END_OF_CHAPTER, SLEEP_EXTEND, SLEEP_CANCEL, APP_BACKGROUND,
        PLAY, PAUSE, SEEK_TO, SKIP_TO_FILE, SET_SPEED,
    )

    fun sessionCommands(base: SessionCommands): SessionCommands = base.buildUpon().apply { all.forEach(::add) }.build()

    fun place(file: Int, ms: Long) = Bundle().apply { putInt(FILE, file); putLong(MS, ms) }
    fun delta(ms: Long) = Bundle().apply { putLong(DELTA_MS, ms) }
    fun duration(ms: Long) = Bundle().apply { putLong(DURATION_MS, ms) }
    fun file(file: Int) = Bundle().apply { putInt(FILE, file) }
    fun speed(speed: Float) = Bundle().apply { putFloat(SPEED, speed) }

    private fun command(name: String) = SessionCommand("io.github.andrepaim.libretto.playback.$name", Bundle.EMPTY)
}
