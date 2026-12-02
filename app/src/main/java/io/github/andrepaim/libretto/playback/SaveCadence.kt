package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.data.AudioPlace

// The 10-second cadence is adapted from DistillPod's ProgressCheckpoints
// (app/src/main/java/dev/distillpod/android/playback/ProgressPersistence.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee, GPL-3.0-only): boundaries are saved exactly, continuous
// playback at most every 10 s. Here it counts elapsed playing time only, and any save restarts it.

/** The moments rule P4 names (docs/position-rules.md), plus the service stopping. */
enum class SaveReason {
    PAUSE,
    SEEK,
    /** The playing file changed: playback went on to the next one, or a part was chosen. */
    FILE_CHANGE,
    /** A checked skip was jumped over: the audio place is at its end. */
    SKIP,
    /** 10 seconds of elapsed playback since the last save. */
    PERIODIC,
    BACKGROUND,
    /** The playback service is being destroyed, or the app's task was removed. The last event. */
    SERVICE_STOPPED,
}

/** A moment to save the place: the orchestrator writes [place] to the position store. */
data class SavePoint(val reason: SaveReason, val place: AudioPlace, val isPlaying: Boolean)

/** How often a periodic save is due while playing. */
const val SAVE_INTERVAL_MS = 10_000L

/**
 * Counts elapsed playing time ([now] is a monotonic clock such as `SystemClock.elapsedRealtime`),
 * so the cadence is the same at any speed: at 2× a save comes every 20 s of audio. Time paused
 * does not count. Not thread-safe: the player's thread only.
 */
class SaveCadence(private val intervalMs: Long = SAVE_INTERVAL_MS) {
    private var played = 0L
    private var since: Long? = null

    fun playing(now: Long) {
        if (since == null) since = now
    }

    fun paused(now: Long) {
        since?.let { played += (now - it).coerceAtLeast(0) }
        since = null
    }

    /** True when a periodic save is due. The caller saves and then calls [saved]. */
    fun tick(now: Long): Boolean {
        val start = since ?: return false
        played += (now - start).coerceAtLeast(0)
        since = now
        return played >= intervalMs
    }

    /** The place was just saved, for any reason: the next periodic save is [intervalMs] of playing away. */
    fun saved(now: Long) {
        played = 0
        if (since != null) since = now
    }
}
