package io.github.andrepaim.libretto.transcripts

import libretto.core.transcript.QueuedRecording

/** Part [part] of recording [recording]: one recognition. */
data class TranscriptTask(val recording: String, val part: Int)

/**
 * The order the queue takes its work in. Pure, so each rule is tested on its own.
 *
 * - Recordings: the one being listened to first, when it is queued; then the others in the order
 *   they were asked for.
 * - Parts of a recording: its focus (the part being listened to, or where the person was), then
 *   the parts after it in order, then the parts before it, from the first.
 * - The next task is the first part in that order that can run: on the phone, not failed, not done.
 */
object QueueOrder {
    fun parts(count: Int, focus: Int): List<Int> {
        if (count <= 0) return emptyList()
        val f = focus.coerceIn(0, count - 1)
        return (f until count) + (0 until f)
    }

    fun recordings(queued: List<QueuedRecording>, listening: String?): List<QueuedRecording> {
        val first = queued.firstOrNull { it.id == listening } ?: return queued
        return listOf(first) + queued.filter { it !== first }
    }

    /** The first task that [runnable] allows, or null. [partCount] is null for a recording not known yet. */
    fun next(
        queued: List<QueuedRecording>,
        listening: String?,
        partCount: (String) -> Int?,
        runnable: (QueuedRecording, Int) -> Boolean,
    ): TranscriptTask? {
        for (r in recordings(queued, listening)) {
            val n = partCount(r.id) ?: continue
            for (p in parts(n, r.focus)) if (p !in r.failed && runnable(r, p)) return TranscriptTask(r.id, p)
        }
        return null
    }
}
