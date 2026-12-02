package io.github.andrepaim.libretto.playback

// Adapted from DistillPod's core/src/main/kotlin/dev/distillpod/core/SleepTimer.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): the countdown of playing time, its
// fade and extension are DistillPod's. "End of episode" became "end of chapter", which stops at a
// chapter boundary the pack gives, inside a file or at its end, instead of at the end of an item.

/** The volume fades out over this much playing time before a countdown pauses. */
const val SLEEP_FADE_MS = 15_000L

/** One "extend" adds this much time to a running countdown. */
const val SLEEP_EXTENSION_MS = 5 * 60_000L

/** What the playback layer applies after a tick of the timer. */
sealed interface SleepStep {
    /** Keep playing at [volume]: 1 outside a countdown's fade. */
    data class Play(val volume: Float) : SleepStep

    /** The countdown is over: pause now. The timer has been cleared. */
    data object Pause : SleepStep

    /** Playback reached the chapter's end: pause, with the place at [at] exactly. The timer has been cleared. */
    data class PauseAt(val at: FilePoint) : SleepStep
}

/** For the screens: what the timer is set to. A countdown is anchored to a monotonic clock so a viewer can count down by itself. */
sealed interface SleepStatus {
    data class Countdown(val remainingMs: Long, val counting: Boolean, val anchorMs: Long) : SleepStatus {
        fun remainingAt(nowMs: Long): Long =
            if (counting) (remainingMs - (nowMs - anchorMs).coerceAtLeast(0)).coerceAtLeast(0) else remainingMs
    }

    /** Playback will pause at [stop]: the end of the chapter now playing. */
    data class EndOfChapter(val stop: FilePoint) : SleepStatus
}

/** Perceptually smoother than a linear ramp: full volume at [fadeMs] remaining, silent at zero. */
fun sleepFadeVolume(remainingMs: Long, fadeMs: Long): Float {
    if (remainingMs >= fadeMs) return 1f
    if (remainingMs <= 0) return 0f
    val fraction = remainingMs.toFloat() / fadeMs
    return fraction * fraction
}

/**
 * The places where a chapter ends, in recording order, from the pack (see [ChapterEnds]). A
 * chapter that ends with its file is given as that file at its length.
 */
class ChapterStops(points: List<FilePoint>, val clock: RecordingClock) {
    private val sorted: List<Pair<Long, FilePoint>> = points.map { clock.toRecording(it) to clock.clamp(it) }.sortedBy { it.first }

    /** The first stop strictly after [at]; the end of the recording when none is. */
    fun after(at: FilePoint): FilePoint {
        val ms = clock.toRecording(at)
        return sorted.firstOrNull { it.first > ms }?.second ?: clock.at(clock.totalMs)
    }

    companion object {
        /** Every file's end: for a recording whose chapters have no times. */
        fun fileEnds(clock: RecordingClock) = ChapterStops((0 until clock.fileCount).map { FilePoint(it, clock.durationOf(it)) }, clock)
    }
}

/**
 * The sleep timer, owned by the playback service and kept in memory only: it is lost when the
 * service stops. A countdown consumes playing time only ([advance] is fed what was played), so a
 * pause freezes it. End of chapter stops at the first chapter boundary after the place when it was
 * set; a seek or a chosen part moves the stop to the end of the chapter then playing ([moved]).
 */
class SleepTimer(private val fadeMs: Long = SLEEP_FADE_MS) {
    /** Remaining playing time of a countdown; zero for end of chapter or when not set. */
    var remainingMs = 0L
        private set

    /** Where end of chapter stops; null for a countdown or when not set. */
    var chapterStop: FilePoint? = null
        private set

    // The recording the stop belongs to; places are compared in recording time.
    private var clock: RecordingClock? = null

    val active: Boolean get() = remainingMs > 0 || chapterStop != null

    fun start(durationMs: Long) {
        require(durationMs > 0) { "Sleep timer duration must be positive" }
        chapterStop = null
        remainingMs = durationMs
    }

    fun startEndOfChapter(at: FilePoint, stops: ChapterStops) {
        remainingMs = 0
        clock = stops.clock
        chapterStop = stops.after(at)
    }

    /** Adds time to a running countdown; end of chapter has no duration to extend. */
    fun extend(byMs: Long = SLEEP_EXTENSION_MS): Boolean {
        if (chapterStop != null || remainingMs <= 0 || byMs <= 0) return false
        remainingMs += byMs
        return true
    }

    fun cancel() {
        remainingMs = 0
        chapterStop = null
    }

    /** Consumes [playedMs] of playing time. Null when the timer is not set. */
    fun advance(playedMs: Long): SleepStep? {
        if (chapterStop != null) return SleepStep.Play(1f)
        if (remainingMs <= 0) return null
        remainingMs = (remainingMs - playedMs.coerceAtLeast(0)).coerceAtLeast(0)
        if (remainingMs == 0L) return SleepStep.Pause
        return SleepStep.Play(sleepFadeVolume(remainingMs, fadeMs))
    }

    /** During continuous playback, at [now]: has the chapter's end been reached? Null when the timer is not set. */
    fun check(now: FilePoint): SleepStep? {
        val stop = chapterStop ?: return if (remainingMs > 0) SleepStep.Play(1f) else null
        val clock = clock ?: return SleepStep.Play(1f)
        if (clock.toRecording(now) < clock.toRecording(stop)) return SleepStep.Play(1f)
        cancel()
        return SleepStep.PauseAt(stop)
    }

    /** The place was moved by a seek or a chosen part: end of chapter now means the chapter playing there. */
    fun moved(to: FilePoint, stops: ChapterStops) {
        if (chapterStop != null) {
            clock = stops.clock
            chapterStop = stops.after(to)
        }
    }

    /** Whether the stop is the end of its file, where the player itself can pause exactly. */
    fun chapterStopIsFileEnd(clock: RecordingClock): Boolean {
        val stop = chapterStop ?: return false
        return stop.ms >= clock.durationOf(stop.file)
    }

    /** File [file] played to its end. True when that end was the stop; the timer is then cleared. */
    fun fileEnded(file: Int): Boolean {
        val stop = chapterStop ?: return false
        val clock = clock ?: return false
        if (stop.file != file || stop.ms < clock.durationOf(file)) return false
        cancel()
        return true
    }

    fun status(counting: Boolean, nowMs: Long): SleepStatus? = when (val stop = chapterStop) {
        null -> if (remainingMs > 0) SleepStatus.Countdown(remainingMs, counting, nowMs) else null
        else -> SleepStatus.EndOfChapter(stop)
    }
}
