package io.github.andrepaim.libretto.playback

/** The speeds offered: 0.5× to 3×, as DistillPod's PlaybackSpeeds (MIN, MAX). Pitch is always kept. */
object PlaybackSpeed {
    const val MIN = 0.5f
    const val MAX = 3f

    /** [speed] inside the range; a speed that is not a positive number is normal speed. */
    fun clamp(speed: Float): Float = if (!speed.isFinite() || speed <= 0f) 1f else speed.coerceIn(MIN, MAX)
}

/** The transport row's amounts, also used for the lock screen's and headset's seek back and forward. */
const val SEEK_BACK_MS = 15_000L
const val SEEK_FORWARD_MS = 30_000L

/**
 * How often the playback service reports the position while playing. A sentence is lit at most
 * this late after its start (plus a frame of the screen), well inside the 100 ms the highlight
 * allows. Nothing is polled while paused.
 */
const val POSITION_TICK_MS = 50L
