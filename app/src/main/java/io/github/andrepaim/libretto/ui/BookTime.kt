package io.github.andrepaim.libretto.ui

import kotlin.math.roundToLong

/** Listening time at the current speed. Missing lengths before the playhead don't matter. */
internal fun bookTimeLeftMs(lengths: List<Long>, index: Int, positionMs: Long, speed: Float): Long? {
    if (index !in lengths.indices || speed <= 0 || !speed.isFinite()) return null
    var remaining = 0L
    for (i in index..lengths.lastIndex) {
        val duration = lengths[i]
        if (duration <= 0) return null
        remaining += if (i == index) duration - positionMs.coerceIn(0, duration) else duration
    }
    return (remaining / speed.toDouble()).roundToLong()
}
