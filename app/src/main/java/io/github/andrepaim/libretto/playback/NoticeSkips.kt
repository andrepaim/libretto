package io.github.andrepaim.libretto.playback

// Checked skips (docs/position-rules.md, P20). The ranges come from core's Timeline.skipsOf(file);
// this file only decides when to jump over them. The idea of sparing a range the person sought into
// until the place leaves it comes from DistillPod's ReviewedAdSkipping
// (core/src/main/kotlin/dev/distillpod/core/ReviewedAdSkipping.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee, GPL-3.0-only); the rules for "Play it", linked files,
// skips at a file's end and touching skips are Libretto's.

/** A checked skip of one file, `[startMs, endMs)`, as the pack gives it (`kind`: "notice", "closing", …). */
data class SkipRange(val startMs: Long, val endMs: Long, val kind: String?) {
    operator fun contains(ms: Long) = ms >= startMs && ms < endMs
}

/** What was jumped over, for the line "Skipped the LibriVox notice (0:18) · Play it". */
data class SkippedNotice(val file: Int, val startMs: Long, val endMs: Long, val kind: String?) {
    val durationMs: Long get() = endMs - startMs
}

data class SkipJump(val to: FilePoint, val skipped: SkippedNotice)

/** What last moved the place, as far as skipping cares. */
sealed interface LastAction {
    /** Playback ran on, started, resumed, or a part was chosen: skips apply. */
    data object Playback : LastAction

    /** The person sought to [to] (scrubber, ±15/30 s, lock screen). A skip holding [to] is spared until the place leaves it. */
    data class PersonSeeked(val to: FilePoint) : LastAction

    /** "Play it" on [notice]: its skip is spared until another file has played. */
    data class PlayIt(val notice: SkippedNotice) : LastAction
}

/**
 * The decision, with no state of its own: at place [at], with [ranges] the checked skips of
 * `at.file` in time order, should playback jump, and where to? Only in a [linked] file and with
 * the setting [enabled]. A skip that ends at its file's end goes on to the next file at 0 (or to the
 * end of the recording). Skips that touch are jumped in one go.
 */
fun skipDecision(
    at: FilePoint,
    ranges: List<SkipRange>,
    enabled: Boolean,
    linked: Boolean,
    last: LastAction,
    clock: RecordingClock,
): SkipJump? {
    if (!enabled || !linked) return null
    val spared: (SkipRange) -> Boolean = when (last) {
        LastAction.Playback -> { _ -> false }
        is LastAction.PersonSeeked -> { r -> last.to.file == at.file && last.to.ms in r }
        is LastAction.PlayIt -> { r -> last.notice.file == at.file && r.startMs >= last.notice.startMs && r.endMs <= last.notice.endMs }
    }
    val first = ranges.firstOrNull { at.ms in it && !spared(it) } ?: return null
    var end = first.endMs
    while (true) {
        val next = ranges.firstOrNull { end in it && it.endMs > end && !spared(it) } ?: break
        end = next.endMs
    }
    val duration = clock.durationOf(at.file)
    val to = if (end >= duration) clock.at(clock.toRecording(FilePoint(at.file, duration))) else FilePoint(at.file, end)
    return SkipJump(to, SkippedNotice(at.file, first.startMs, end, first.kind))
}

/**
 * Remembers the last action between decisions. Not thread-safe: the player's thread only.
 * The playback layer calls [personSeeked] for a seek by the person, [fileStarted] when a part is
 * chosen, [playIt] for "Play it", and [decide] on every position tick while playing.
 */
class NoticeSkipper {
    var last: LastAction = LastAction.Playback
        private set

    fun personSeeked(to: FilePoint) {
        // A seek inside the skip already spared, or back into a skip played on purpose, keeps it spared.
        val current = last
        if (current is LastAction.PlayIt && current.notice.file == to.file) return
        last = LastAction.PersonSeeked(to)
    }

    /** A part was chosen (the place is at its start or a known place): forget a seek; "Play it" lasts only within its file. */
    fun fileStarted(at: FilePoint) {
        val current = last
        if (current is LastAction.PlayIt && current.notice.file == at.file && at.ms in current.notice.startMs until current.notice.endMs) return
        last = LastAction.Playback
    }

    fun playIt(notice: SkippedNotice) {
        last = LastAction.PlayIt(notice)
    }

    fun decide(at: FilePoint, ranges: List<SkipRange>, enabled: Boolean, linked: Boolean, clock: RecordingClock): SkipJump? {
        forgetWhenLeft(at, ranges)
        return skipDecision(at, ranges, enabled, linked, last, clock)
    }

    private fun forgetWhenLeft(at: FilePoint, ranges: List<SkipRange>) {
        when (val current = last) {
            LastAction.Playback -> Unit
            is LastAction.PersonSeeked -> {
                val held = if (current.to.file == at.file) ranges.firstOrNull { current.to.ms in it } else null
                if (held == null || at.ms !in held) last = LastAction.Playback
            }
            is LastAction.PlayIt -> if (current.notice.file != at.file) last = LastAction.Playback
        }
    }
}
