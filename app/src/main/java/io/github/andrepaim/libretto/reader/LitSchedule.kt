package io.github.andrepaim.libretto.reader

import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.Gap
import libretto.core.Lit
import libretto.core.PositionRules
import kotlin.math.ceil

/** Where the audio is: a file of the recording (its index) and the millisecond in it. */
data class Playhead(val file: Int, val ms: Long)

/**
 * One state of the player and the moment it was seen, on a monotonic clock in milliseconds.
 *
 * The seam's [PlayerState] carries no time of its own, so the moment is when the reader received
 * it; a player that stamps its position (as Media3's does) would make this exact. See the report.
 */
data class PlayerSample(val state: PlayerState, val at: Long) {
    /**
     * Where the audio is at [now]: while playing, the reported position moved on by the time since
     * at the playing speed, on into the next file at the end of one, as the player does; it stops
     * at the end of the last file.
     */
    fun playheadAt(now: Long): Playhead {
        val s = state
        var file = s.fileIndex
        var ms = s.positionMs
        val durations = s.fileDurationsMs
        if (!s.isPlaying || now <= at || file !in durations.indices) return Playhead(file, ms)
        ms += ((now - at) * s.speed.toDouble()).toLong()
        while (file < durations.lastIndex && ms >= durations[file]) {
            ms -= durations[file]
            file++
        }
        if (file == durations.lastIndex) ms = ms.coerceAtMost(durations[file])
        return Playhead(file, ms)
    }
}

/**
 * What the reader lights (P4, P5, P19, P21), as the screen needs it.
 *
 * - [sentence]: the lit sentence, as [PositionRules.lit] names it; null in a gap, a skip, audio
 *   without text, or a file that is not linked.
 * - [gap]: what plays when nothing is lit in a linked file (P19), and [markerBefore], the timed
 *   sentence before which the thin marker stands, when the stretch is a checked notice or longer
 *   than [LONG_GAP_MS] (the pauses between sentences get no marker).
 * - [linked]: the file playing is linked; [waiting]: it has timings but is not linked yet (P21).
 */
data class LitView(
    val sentence: Int? = null,
    val gap: Gap? = null,
    val markerBefore: Int? = null,
    val file: Int = 0,
    val linked: Boolean = false,
    val waiting: Boolean = false,
) {
    companion object {
        /** A stretch without text at least this long shows its marker; shorter ones are a reader's pause. */
        const val LONG_GAP_MS = 2_000L
    }
}

/**
 * When the lit sentence changes. One [step] says what is lit at a moment, from one [PlayerSample],
 * and when to look again: the next instant at which [PositionRules.lit] can give another answer,
 * which is the end of the lit sentence, the start of the next one, a skip's start or end, or the
 * end of the file. The decision itself is always [PositionRules.lit]'s; the timing map only says
 * when to ask it again.
 *
 * Cost: a step is a few binary searches in the timing map ([libretto.core.Timeline]) and a scan of
 * the file's one or two skips; it runs once per sentence change, not per frame.
 */
object LitSchedule {
    data class Step(val view: LitView, val playhead: Playhead?, val wakeAt: Long?)

    fun step(book: RulesBook?, sample: PlayerSample, now: Long): Step {
        val state = sample.state
        if (book == null) return Step(LitView(file = state.fileIndex), null, null)
        if (!state.loaded) {
            // Nothing plays yet: nothing is lit, but the screen can already tell a linked file from one that waits.
            val f = state.fileIndex
            val linked = book.linked(f)
            return Step(LitView(file = f, linked = linked, waiting = !linked && book.map?.hasTiming(f) == true), null, null)
        }
        val head = sample.playheadAt(now)
        val view = view(book, head)
        val next = if (state.isPlaying) nextChange(book, head, view, state.fileDurationsMs) else null
        val wake = next?.let { now + ceil((it - head.ms) / state.speed.toDouble().coerceAtLeast(0.01)).toLong().coerceAtLeast(1) }
        return Step(view, head, wake)
    }

    private fun view(book: RulesBook, head: Playhead): LitView {
        val m = book.map
        val linked = book.linked(head.file)
        val waiting = !linked && m != null && m.hasTiming(head.file)
        return when (val lit = PositionRules.lit(book, head.file, head.ms)) {
            is Lit.Sentence -> LitView(lit.id, file = head.file, linked = true)
            is Lit.Between -> LitView(gap = lit.gap, markerBefore = marker(book, head, lit.gap), file = head.file, linked = true)
            Lit.Nothing -> LitView(file = head.file, linked = linked, waiting = waiting)
        }
    }

    /** The timed sentence the marker of P19 stands before, if this stretch has one. */
    private fun marker(book: RulesBook, head: Playhead, gap: Gap): Int? {
        val m = book.map ?: return null
        val next = m.textAt(head.file, head.ms) ?: return null
        if (gap != Gap.NOT_IN_TEXT) return next
        val nextTime = m.timeOf(next)
        val end = if (nextTime != null && nextTime.file == head.file && nextTime.startMs > head.ms) nextTime.startMs else m.durationOf(head.file)
        val before = m.lastTimedBefore(next)?.let { m.timeOf(it) }
        val start = if (before != null && before.file == head.file && before.endMs <= head.ms) before.endMs else 0
        return if (end - start >= LitView.LONG_GAP_MS) next else null
    }

    /** The next millisecond of [head]'s file at which the answer of [PositionRules.lit] may change, or null. */
    private fun nextChange(book: RulesBook, head: Playhead, view: LitView, durations: List<Long>): Long? {
        var next: Long? = null
        fun consider(ms: Long) {
            if (ms > head.ms && (next == null || ms < next!!)) next = ms
        }
        if (head.file < durations.lastIndex) consider(durations[head.file]) // on into the next file
        val m = book.map
        if (m != null && view.linked) {
            val lit = view.sentence
            if (lit != null) {
                m.timeOf(lit)?.takeIf { it.file == head.file }?.let { consider(it.endMs) }
            } else {
                m.textAt(head.file, head.ms)?.let { m.timeOf(it) }?.takeIf { it.file == head.file }?.let { consider(it.startMs) }
                for (skip in m.skipsOf(head.file)) {
                    consider(skip.startMs)
                    consider(skip.endMs)
                }
            }
        }
        return next
    }
}
